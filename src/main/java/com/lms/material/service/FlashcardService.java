package com.lms.material.service;

import com.lms.common.util.SafeErrors;
import com.lms.auth.entity.User;
import com.lms.auth.repository.UserRepository;
import com.lms.common.exception.AccessDeniedDomainException;
import com.lms.common.exception.ResourceNotFoundException;
import com.lms.enrollment.repository.EnrollmentRepository;
import com.lms.material.dto.FlashcardDto;
import com.lms.material.entity.Flashcard;
import com.lms.material.entity.FlashcardReview;
import com.lms.material.repository.FlashcardRepository;
import com.lms.material.repository.FlashcardReviewRepository;
import lombok.RequiredArgsConstructor;
import com.lms.material.repository.FlashcardDeckRepository;
import com.lms.material.entity.FlashcardDeck;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class FlashcardService {

    private final FlashcardRepository flashcardRepository;
    private final FlashcardDeckRepository flashcardDeckRepository;
    private final FlashcardReviewRepository reviewRepository;
    private final UserRepository userRepository;
    private final EnrollmentRepository enrollmentRepository;

    /**
     * Quyền dùng một bộ thẻ để ôn: giảng viên của khoá, hoặc học viên CÒN ghi danh khoá đó (ghi danh bị thu hồi khi hoàn tiền thì không còn)
     * và là chủ bộ thẻ cá nhân hoặc bộ thẻ do giảng viên đánh dấu chính thức. Trước đây xem thẻ/chấm điểm ôn không kiểm quyền: ai đăng nhập
     * cũng đọc được nội dung và ghi tiến độ ôn của bất kỳ bộ thẻ nào chỉ cần biết mã.
     */
    private void requireDeckAccess(User user, FlashcardDeck deck) {
        var generation = deck.getMaterialGeneration();
        var course = generation.getCourse();
        if (course.getInstructor().getId().equals(user.getId())) {
            return;
        }
        if (!enrollmentRepository.existsByUser_IdAndCourse_Id(user.getId(), course.getId())) {
            throw new AccessDeniedDomainException("Bạn chưa sở hữu khóa học này");
        }
        boolean owner = generation.getUser() != null && generation.getUser().getId().equals(user.getId());
        if (!owner && !Boolean.TRUE.equals(deck.getIsOfficial())) {
            throw new AccessDeniedDomainException("Học liệu này thuộc về người khác");
        }
    }

    /**
     * Update flashcard content (frontText / backText). Only owner of personal material can edit.
     */
    @Transactional
    public void updateFlashcard(String userEmail, Long flashcardId, FlashcardDto.UpdateReq req) {
        Flashcard flashcard = flashcardRepository.findById(flashcardId)
                .orElseThrow(() -> new ResourceNotFoundException("Flashcard", flashcardId));

        // Verify ownership: the material generation must belong to this user
        var matGen = flashcard.getFlashcardDeck().getMaterialGeneration();
        if (!matGen.getUser().getEmail().equals(userEmail)) {
            throw new IllegalArgumentException("Bạn không có quyền sửa flashcard này.");
        }

        if (req.frontText() != null && !req.frontText().isBlank()) {
            flashcard.setFrontText(req.frontText().trim());
        }
        if (req.backText() != null && !req.backText().isBlank()) {
            flashcard.setBackText(req.backText().trim());
        }
        flashcardRepository.save(flashcard);
    }

    /**
     * Delete flashcard. Only owner of personal material can delete.
     */
    @Transactional
    public void deleteFlashcard(String userEmail, Long flashcardId) {
        Flashcard flashcard = flashcardRepository.findById(flashcardId)
                .orElseThrow(() -> new ResourceNotFoundException("Flashcard", flashcardId));

        var matGen = flashcard.getFlashcardDeck().getMaterialGeneration();
        if (!matGen.getUser().getEmail().equals(userEmail)) {
            throw new IllegalArgumentException("Bạn không có quyền xóa flashcard này.");
        }

        reviewRepository.deleteByFlashcard_Id(flashcardId);
        flashcardRepository.delete(flashcard);
    }

    /**
     * Add a new flashcard to a deck. Only owner can add.
     */
    @Transactional
    public FlashcardDto.CardWithReview addFlashcard(String userEmail, Long generationId, FlashcardDto.AddReq req) {
        FlashcardDeck deck = flashcardDeckRepository.findByMaterialGeneration_Id(generationId)
                .orElseThrow(() -> new ResourceNotFoundException("FlashcardDeck (by gen id)", generationId));

        if (!deck.getMaterialGeneration().getUser().getEmail().equals(userEmail)) {
            throw new IllegalArgumentException("Bạn không có quyền thêm flashcard vào bộ này.");
        }

        Flashcard flashcard = new Flashcard();
        flashcard.setFlashcardDeck(deck);
        flashcard.setFrontText(req.frontText().trim());
        flashcard.setBackText(req.backText().trim());
        flashcard = flashcardRepository.save(flashcard);

        return new FlashcardDto.CardWithReview(
                flashcard.getId(), flashcard.getFrontText(), flashcard.getBackText(),
                null, 0, 0, new BigDecimal("2.50"), true
        );
    }

    /**
     * Task 4 — Import CSV hàng loạt flashcard (phía giảng viên). Cột: Front, Back. Lỗi từng
     * dòng được gom lại thay vì fail cả import.
     */
    @Transactional
    public FlashcardDto.ImportResultRes addFlashcardsFromCsv(
            String userEmail, Long generationId, org.springframework.web.multipart.MultipartFile file) {
        FlashcardDeck deck = flashcardDeckRepository.findByMaterialGeneration_Id(generationId)
                .orElseThrow(() -> new ResourceNotFoundException("FlashcardDeck (by gen id)", generationId));

        if (!deck.getMaterialGeneration().getUser().getEmail().equals(userEmail)) {
            throw new IllegalArgumentException("Bạn không có quyền thêm flashcard vào bộ này.");
        }

        java.util.List<String> errors = new java.util.ArrayList<>();
        int imported = 0;

        try (var reader = new com.opencsv.CSVReader(new java.io.InputStreamReader(file.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
            List<String[]> rows = reader.readAll();
            for (int i = 1; i < rows.size(); i++) { // dòng 0 là header
                String[] row = rows.get(i);
                int lineNo = i + 1;
                if (java.util.Arrays.stream(row).allMatch(String::isBlank)) continue; // dòng trống, bỏ qua êm
                // Dấu phẩy không đặt trong ngoặc kép làm nội dung bị cắt sang cột thứ ba, nhập vào sẽ mất chữ.
                if (java.util.Arrays.stream(row).skip(2).anyMatch(cell -> !cell.isBlank())) {
                    errors.add("Dòng " + lineNo + ": có nhiều hơn hai cột. Nếu nội dung có dấu phẩy, vui lòng đặt nội dung đó trong dấu ngoặc kép");
                    continue;
                }

                String front = row[0].trim();
                String back = row.length > 1 ? row[1].trim() : "";
                if (front.isEmpty() || back.isEmpty()) {
                    errors.add("Dòng " + lineNo + ": thiếu mặt trước hoặc mặt sau");
                    continue;
                }

                Flashcard flashcard = new Flashcard();
                flashcard.setFlashcardDeck(deck);
                flashcard.setFrontText(front);
                flashcard.setBackText(back);
                flashcardRepository.save(flashcard);
                imported++;
            }
        } catch (Exception e) {
            throw new IllegalArgumentException("Không đọc được file CSV. " + SafeErrors.forClient(e));
        }

        return new FlashcardDto.ImportResultRes(imported, errors);
    }

    /**
     * UpComming_Plan.md B2 — Import ngược file .txt tab-separated chuẩn Anki/Quizlet vào bộ thẻ
     * CÁ NHÂN của học viên. Khác CSV ở chỗ: phân tách bằng tab (không phải dấu phẩy) và KHÔNG bỏ
     * dòng đầu — file Anki xuất ra thường không có header, bỏ nhầm dòng 1 sẽ mất 1 thẻ thật.
     */
    @Transactional
    public FlashcardDto.ImportResultRes addFlashcardsFromTxt(
            String userEmail, Long generationId, org.springframework.web.multipart.MultipartFile file) {
        FlashcardDeck deck = flashcardDeckRepository.findByMaterialGeneration_Id(generationId)
                .orElseThrow(() -> new ResourceNotFoundException("FlashcardDeck (by gen id)", generationId));

        if (!deck.getMaterialGeneration().getUser().getEmail().equals(userEmail)) {
            throw new IllegalArgumentException("Bạn không có quyền thêm flashcard vào bộ này.");
        }

        java.util.List<String> errors = new java.util.ArrayList<>();
        int imported = 0;

        var parser = new com.opencsv.CSVParserBuilder().withSeparator('\t').build();
        try (var reader = new com.opencsv.CSVReaderBuilder(
                new java.io.InputStreamReader(file.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))
                .withCSVParser(parser).build()) {
            List<String[]> rows = reader.readAll();
            for (int i = 0; i < rows.size(); i++) { // KHÔNG bỏ dòng 0 — file Anki không có header
                String[] row = rows.get(i);
                int lineNo = i + 1;
                if (row.length < 2 || row[0] == null || row[0].isBlank()) continue; // dòng trống, bỏ qua êm

                String front = row[0].trim();
                String back = row[1] != null ? row[1].trim() : "";
                if (front.isEmpty() || back.isEmpty()) {
                    errors.add("Dòng " + lineNo + ": thiếu mặt trước hoặc mặt sau");
                    continue;
                }

                Flashcard flashcard = new Flashcard();
                flashcard.setFlashcardDeck(deck);
                flashcard.setFrontText(front);
                flashcard.setBackText(back);
                flashcardRepository.save(flashcard);
                imported++;
            }
        } catch (Exception e) {
            throw new IllegalArgumentException("Không đọc được file .txt. " + SafeErrors.forClient(e));
        }

        return new FlashcardDto.ImportResultRes(imported, errors);
    }

    /**
     * Get all cards in a deck with SRS review state for the current user.
     * Returns cards grouped by: new (no review yet), learning (reviewed but due), review (reviewed and not due).
     */
    @Transactional(readOnly = true)
    public List<FlashcardDto.CardWithReview> getDeckCardsWithReview(String userEmail, Long deckId) {
        User student = userRepository.findByEmail(userEmail)
                .orElseThrow(() -> new ResourceNotFoundException("User", userEmail));

        FlashcardDeck deck = flashcardDeckRepository.findById(deckId)
                .orElseThrow(() -> new ResourceNotFoundException("FlashcardDeck", deckId));
        requireDeckAccess(student, deck);

        List<Flashcard> cards = flashcardRepository.findByFlashcardDeck_Id(deckId);
        List<FlashcardReview> reviews = reviewRepository.findByUser_IdAndFlashcard_FlashcardDeck_Id(student.getId(), deckId);

        // Map flashcardId -> review for O(1) lookup
        Map<Long, FlashcardReview> reviewMap = reviews.stream()
                .collect(Collectors.toMap(r -> r.getFlashcard().getId(), Function.identity()));

        LocalDateTime today = LocalDateTime.now();

        return cards.stream().map(card -> {
            FlashcardReview review = reviewMap.get(card.getId());
            if (review == null) {
                // New card — never reviewed
                return new FlashcardDto.CardWithReview(
                        card.getId(), card.getFrontText(), card.getBackText(),
                        null, 0, 0, new BigDecimal("2.50"), true
                );
            }
            boolean isDue = review.getNextReviewAt() != null && !review.getNextReviewAt().isAfter(today);
            return new FlashcardDto.CardWithReview(
                    card.getId(), card.getFrontText(), card.getBackText(),
                    review.getNextReviewAt(), review.getIntervalDays(),
                    review.getRepetitions(), review.getEasiness(), isDue
            );
        }).toList();
    }

    @Transactional
    public FlashcardDto.ReviewRes reviewCard(String studentEmail, Long flashcardId, FlashcardDto.ReviewReq req) {
        User student = userRepository.findByEmail(studentEmail)
                .orElseThrow(() -> new ResourceNotFoundException("User", studentEmail));
        
        Flashcard flashcard = flashcardRepository.findById(flashcardId)
                .orElseThrow(() -> new ResourceNotFoundException("Flashcard", flashcardId));
        requireDeckAccess(student, flashcard.getFlashcardDeck());

        FlashcardReview review = reviewRepository.findByUser_IdAndFlashcard_Id(student.getId(), flashcardId)
                .orElseGet(() -> {
                    FlashcardReview newReview = new FlashcardReview();
                    newReview.setUser(student);
                    newReview.setFlashcard(flashcard);
                    newReview.setEasiness(new BigDecimal("2.50"));
                    newReview.setIntervalDays(0);
                    newReview.setRepetitions(0);
                    newReview.setNextReviewAt(LocalDateTime.now());
                    return newReview;
                });

        int q = req.quality();
        if (q < 0 || q > 5) {
            throw new IllegalArgumentException("Quality must be between 0 and 5");
        }

        int repetitions = review.getRepetitions();
        BigDecimal easiness = review.getEasiness();
        int intervalDays = review.getIntervalDays();
        int intervalMinutes = 0;

        if (q >= 3) {
            if (repetitions == 0) {
                intervalMinutes = q == 5 ? 3 * 24 * 60 : 10;
            } else if (repetitions == 1) {
                intervalMinutes = 6 * 24 * 60;
            } else {
                int days = Math.max(1, (int) Math.round(Math.max(1, intervalDays) * easiness.doubleValue()));
                intervalMinutes = days * 24 * 60;
            }
            repetitions++;
        } else {
            repetitions = 0;
            intervalMinutes = q == 2 ? 6 : 1;
        }

        // EF' = EF + (0.1 - (5 - q) * (0.08 + (5 - q) * 0.02))
        double newEasiness = easiness.doubleValue() + (0.1 - (5 - q) * (0.08 + (5 - q) * 0.02));
        if (newEasiness < 1.3) newEasiness = 1.3;
        
        review.setEasiness(BigDecimal.valueOf(newEasiness).setScale(2, RoundingMode.HALF_UP));
        review.setRepetitions(repetitions);
        review.setIntervalDays(Math.max(0, intervalMinutes / (24 * 60)));
        review.setNextReviewAt(LocalDateTime.now().plusMinutes(intervalMinutes));

        review = reviewRepository.save(review);

        return new FlashcardDto.ReviewRes(
                flashcardId,
                review.getNextReviewAt(),
                review.getIntervalDays(),
                review.getRepetitions(),
                review.getEasiness()
        );
    }
}
