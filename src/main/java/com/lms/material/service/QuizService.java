package com.lms.material.service;

import com.lms.common.util.SafeErrors;
import com.lms.auth.entity.User;
import com.lms.auth.repository.UserRepository;
import com.lms.auth.security.AccountRestrictionService;
import com.lms.auth.service.XpService;
import com.lms.catalog.entity.Course;
import com.lms.catalog.repository.CourseRepository;
import com.lms.common.exception.AccessDeniedDomainException;
import com.lms.common.exception.ResourceNotFoundException;
import com.lms.enrollment.repository.EnrollmentRepository;
import com.lms.common.storage.StorageService;
import com.lms.material.dto.QuizAttemptDto;
import com.lms.material.entity.*;
import com.lms.material.repository.*;
import lombok.RequiredArgsConstructor;
import org.apache.tika.Tika;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@lombok.extern.slf4j.Slf4j
public class QuizService {

    private final QuizRepository quizRepository;
    private final QuizQuestionRepository quizQuestionRepository;
    private final QuizOptionRepository quizOptionRepository;
    private final QuizAttemptRepository quizAttemptRepository;
    private final QuizAnswerRepository quizAnswerRepository;
    private final UserRepository userRepository;
    private final AccountRestrictionService accountRestrictionService;
    private final CourseRepository courseRepository;
    private final EnrollmentRepository enrollmentRepository;
    private final org.springframework.web.client.RestTemplate restTemplate;
    private final com.lms.common.config.AiWorkerConfig aiWorkerConfig;
    private final com.lms.enrollment.service.LessonProgressService lessonProgressService;
    private final QuizAttemptViolationRepository quizAttemptViolationRepository;
    private final ProctoringRecordingRepository proctoringRecordingRepository;
    private final StorageService storageService;
    private final org.springframework.context.ApplicationEventPublisher eventPublisher;
    private final XpService xpService;
    private final ProctoringFrameClient proctoringFrameClient;
    private final ProctoringSettings proctoringSettings;
    private final org.springframework.transaction.support.TransactionTemplate transactionTemplate;
    private final Tika tika = new Tika();

    /** Cùng ngưỡng "đạt" đã dùng ở Gradebook/LessonProgressService.recalculateEnrollmentProgress
     * (thang điểm 0-10) — không bịa ngưỡng mới riêng cho XP. */
    private static final BigDecimal QUIZ_PASS_SCORE = new BigDecimal("5.00");

    private static final String CSV_QUOTE_HINT = "Nếu nội dung có dấu phẩy, vui lòng đặt nội dung đó trong dấu ngoặc kép";

    @Transactional
    public void updateQuizSettings(String instructorEmail, Long quizId, com.lms.material.dto.QuizDto.QuizSettingsReq req) {
        Quiz quiz = quizRepository.findById(quizId)
                .orElseThrow(() -> new ResourceNotFoundException("Quiz", quizId));
        Course course = quiz.getMaterialGeneration().getCourse();
        
        if (!course.getInstructor().getEmail().equals(instructorEmail)) {
            throw new AccessDeniedDomainException("Chi giang vien cua khoa hoc moi duoc sua cau hinh bai thi");
        }
        
        // Đổi loại Quick Check <-> Thi chính thức khi đã có học viên làm bài sẽ làm sai nghĩa kết quả cũ (giờ, số lượt, giám sát) nên chặn.
        if (req.quizType() != null && req.quizType() != quiz.getQuizType() && quizAttemptRepository.countByQuiz_Id(quizId) > 0) {
            throw new com.lms.common.exception.BusinessRuleViolationException(
                    "Bài này đã có học viên làm nên không thể đổi giữa Quick Check và Thi chính thức. Hãy tạo bài mới nếu bạn cần loại khác.");
        }
        quiz.setRandomPickCount(req.randomPickCount());
        if (req.allowReview() != null) quiz.setAllowReview(req.allowReview());
        quiz.setStartTime(req.startTime());
        quiz.setEndTime(req.endTime());
        quiz.setDurationMinutes(req.durationMinutes());
        quiz.setMaxAttempts(req.maxAttempts());
        if (req.isProctored() != null) quiz.setIsProctored(req.isProctored());
        if (req.maxViolations() != null) quiz.setMaxViolations(req.maxViolations());
        if (req.quizType() != null) quiz.setQuizType(req.quizType());
        quizRepository.save(quiz);
    }

    @Transactional
    public void updateQuestion(String instructorEmail, Long questionId, com.lms.material.dto.QuizDto.QuestionUpdateReq req) {
        QuizQuestion question = quizQuestionRepository.findById(questionId)
                .orElseThrow(() -> new ResourceNotFoundException("QuizQuestion", questionId));
        Course course = question.getQuiz().getMaterialGeneration().getCourse();
        if (!course.getInstructor().getEmail().equals(instructorEmail)) {
            throw new AccessDeniedDomainException("Ban khong co quyen");
        }
        
        question.setContent(req.content());
        question.setIsMultipleChoice(req.isMultipleChoice() != null ? req.isMultipleChoice() : false);
        if (req.topicTag() != null && !req.topicTag().isBlank()) {
            question.setTopicTag(req.topicTag().trim().toLowerCase());
        } else {
            question.setTopicTag(null);
        }
        question.setVideoTimestamp(req.videoTimestamp());
        question.setReferenceLessonId(req.referenceLessonId());
        quizQuestionRepository.save(question);
        
        List<QuizOption> existingOptions = quizOptionRepository.findByQuizQuestion_Id(questionId);
        quizOptionRepository.deleteAll(existingOptions);
        
        if (req.options() != null) {
            for (var optReq : req.options()) {
                QuizOption opt = new QuizOption();
                opt.setQuizQuestion(question);
                opt.setContent(optReq.content());
                opt.setIsCorrect(optReq.isCorrect());
                quizOptionRepository.save(opt);
            }
        }
    }

    @Transactional
    public void addQuestion(String instructorEmail, Long quizId, com.lms.material.dto.QuizDto.QuestionUpdateReq req) {
        Quiz quiz = quizRepository.findById(quizId)
                .orElseThrow(() -> new ResourceNotFoundException("Quiz", quizId));
        Course course = quiz.getMaterialGeneration().getCourse();
        if (!course.getInstructor().getEmail().equals(instructorEmail)) {
            throw new AccessDeniedDomainException("Ban khong co quyen");
        }

        // Determine the next displayOrder
        long maxOrder = quizQuestionRepository.findByQuiz_IdOrderByDisplayOrderAsc(quizId)
                .stream()
                .mapToLong(QuizQuestion::getDisplayOrder)
                .max()
                .orElse(0);

        QuizQuestion question = new QuizQuestion();
        question.setQuiz(quiz);
        question.setContent(req.content());
        question.setIsMultipleChoice(req.isMultipleChoice() != null ? req.isMultipleChoice() : false);
        if (req.topicTag() != null && !req.topicTag().isBlank()) {
            question.setTopicTag(req.topicTag().trim().toLowerCase());
        } else {
            question.setTopicTag(null);
        }
        question.setVideoTimestamp(req.videoTimestamp());
        question.setReferenceLessonId(req.referenceLessonId());
        question.setDisplayOrder((int) maxOrder + 1);
        quizQuestionRepository.save(question);

        if (req.options() != null) {
            for (var optReq : req.options()) {
                QuizOption opt = new QuizOption();
                opt.setQuizQuestion(question);
                opt.setContent(optReq.content());
                opt.setIsCorrect(optReq.isCorrect());
                quizOptionRepository.save(opt);
            }
        }

        if (quiz.getQuestionCount() != null) {
            quiz.setQuestionCount(quiz.getQuestionCount() + 1);
        } else {
            quiz.setQuestionCount(1);
        }
        quizRepository.save(quiz);
    }

    /**
     * Task 4 — Import CSV hàng loạt câu hỏi Quiz (phía giảng viên). Cột: Question Type
     * (SINGLE/MULTI), Question Text, Option A-D, Correct Answer (vd "A" hoặc "A,C" nếu MULTI).
     * Cột "Explanation" trong file mẫu bị bỏ qua khi đọc — QuizQuestion không có field này
     * (đã cố ý xoá theo BR-QUIZ-01/02, xem docblock QuizQuestion). Lỗi từng dòng được gom lại
     * thay vì fail cả import, để giảng viên sửa và tải lại đúng những dòng lỗi.
     */
    @Transactional
    public com.lms.material.dto.QuizDto.ImportResultRes addQuestionsFromCsv(
            String instructorEmail, Long quizId, org.springframework.web.multipart.MultipartFile file) {
        Quiz quiz = quizRepository.findById(quizId)
                .orElseThrow(() -> new ResourceNotFoundException("Quiz", quizId));
        Course course = quiz.getMaterialGeneration().getCourse();
        if (!course.getInstructor().getEmail().equals(instructorEmail)) {
            throw new AccessDeniedDomainException("Ban khong co quyen");
        }

        long nextOrder = quizQuestionRepository.findByQuiz_IdOrderByDisplayOrderAsc(quizId)
                .stream()
                .mapToLong(QuizQuestion::getDisplayOrder)
                .max()
                .orElse(0) + 1;

        List<String> errors = new ArrayList<>();
        int imported = 0;

        try (var reader = new com.opencsv.CSVReader(new java.io.InputStreamReader(file.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
            List<String[]> rows = reader.readAll();
            for (int i = 1; i < rows.size(); i++) { // dòng 0 là header
                String[] row = rows.get(i);
                int lineNo = i + 1;
                try {
                    if (Arrays.stream(row).allMatch(String::isBlank)) continue; // dòng trống, bỏ qua êm
                    if (row.length < 7) {
                        errors.add("Dòng " + lineNo + ": chưa đủ cột theo tệp mẫu");
                        continue;
                    }
                    // Dấu phẩy không đặt trong ngoặc kép làm lệch cột: dòng dài hơn mẫu, hoặc đáp án thứ hai tràn sang cột giải thích.
                    if (Arrays.stream(row).skip(8).anyMatch(cell -> !cell.isBlank())
                            || (row.length > 7 && row[7].trim().matches("[A-Da-d]"))) {
                        errors.add("Dòng " + lineNo + ": có nhiều cột hơn tệp mẫu. " + CSV_QUOTE_HINT);
                        continue;
                    }

                    boolean isMultiple = row[0].trim().equalsIgnoreCase("MULTI");
                    String questionText = row[1].trim();
                    String[] optionTexts = { row[2].trim(), row[3].trim(), row[4].trim(), row[5].trim() };
                    Set<String> correctLetters = Arrays.stream(row[6].split(","))
                            .map(String::trim).map(String::toUpperCase)
                            .filter(s -> !s.isEmpty())
                            .collect(Collectors.toSet());

                    if (questionText.isEmpty()) {
                        errors.add("Dòng " + lineNo + ": thiếu nội dung câu hỏi");
                        continue;
                    }
                    if (correctLetters.isEmpty()) {
                        errors.add("Dòng " + lineNo + ": thiếu đáp án đúng");
                        continue;
                    }

                    List<String> letters = List.of("A", "B", "C", "D");
                    boolean unknownAnswer = correctLetters.stream().anyMatch(letter ->
                            !letters.contains(letter) || optionTexts[letters.indexOf(letter)].isEmpty());
                    if (unknownAnswer) {
                        errors.add("Dòng " + lineNo + ": đáp án đúng cần là A, B, C hoặc D và ứng với lựa chọn có nội dung. "
                                + CSV_QUOTE_HINT);
                        continue;
                    }
                    if (!isMultiple && correctLetters.size() > 1) {
                        errors.add("Dòng " + lineNo + ": câu SINGLE chỉ có một đáp án đúng. Câu có nhiều đáp án vui lòng ghi loại MULTI");
                        continue;
                    }

                    QuizQuestion question = new QuizQuestion();
                    question.setQuiz(quiz);
                    question.setContent(questionText);
                    question.setIsMultipleChoice(isMultiple);
                    question.setDisplayOrder((int) nextOrder++);
                    quizQuestionRepository.save(question);

                    for (int optIdx = 0; optIdx < 4; optIdx++) {
                        if (optionTexts[optIdx].isEmpty()) continue;
                        QuizOption opt = new QuizOption();
                        opt.setQuizQuestion(question);
                        opt.setContent(optionTexts[optIdx]);
                        opt.setIsCorrect(correctLetters.contains(letters.get(optIdx)));
                        quizOptionRepository.save(opt);
                    }

                    imported++;
                } catch (Exception rowEx) {
                    errors.add("Dòng " + lineNo + ": " + rowEx.getMessage());
                }
            }
        } catch (Exception e) {
            throw new IllegalArgumentException("Không đọc được file CSV. " + SafeErrors.forClient(e));
        }

        if (imported > 0) {
            quiz.setQuestionCount((quiz.getQuestionCount() != null ? quiz.getQuestionCount() : 0) + imported);
            quizRepository.save(quiz);
        }

        return new com.lms.material.dto.QuizDto.ImportResultRes(imported, errors);
    }

    /**
     * UpComming_Plan.md A5 — Export PDF đề trắng (mode=blank, đáp án in riêng trang cuối) hoặc
     * cheatsheet (mode=cheatsheet, câu hỏi + đáp án đúng in liền nhau để ôn nhanh). Dùng chung
     * OpenPDF vừa thêm ở A1 (Certificate), không thêm lib PDF thứ 2.
     */
    @Transactional(readOnly = true)
    public byte[] exportQuizPdf(Quiz quiz, boolean cheatsheet) {
        List<QuizQuestion> questions = quizQuestionRepository.findByQuiz_IdOrderByDisplayOrderAsc(quiz.getId());
        try {
            var document = new com.lowagie.text.Document(com.lowagie.text.PageSize.A4, 45, 45, 50, 50);
            var out = new java.io.ByteArrayOutputStream();
            com.lowagie.text.pdf.PdfWriter.getInstance(document, out);
            document.open();

            // Base-14 Helvetica không có glyph tiếng Việt — dùng DejaVu Sans nhúng (VietnamesePdfFonts).
            com.lowagie.text.pdf.BaseFont bfRegular = com.lms.common.util.VietnamesePdfFonts.loadRegular();
            com.lowagie.text.pdf.BaseFont bfBold = com.lms.common.util.VietnamesePdfFonts.loadBold();
            var titleFont = new com.lowagie.text.Font(bfBold, 18);
            var questionFont = new com.lowagie.text.Font(bfBold, 12);
            var optionFont = new com.lowagie.text.Font(bfRegular, 11);
            var correctFont = new com.lowagie.text.Font(bfBold, 11, com.lowagie.text.Font.NORMAL, new java.awt.Color(5, 150, 105));

            String title = quiz.getMaterialGeneration() != null && quiz.getMaterialGeneration().getTitle() != null
                    ? quiz.getMaterialGeneration().getTitle()
                    : "Đề thi";
            var titlePar = new com.lowagie.text.Paragraph(cheatsheet ? title + " — Cheatsheet" : title, titleFont);
            titlePar.setSpacingAfter(20);
            document.add(titlePar);

            java.util.List<String> answerKey = new java.util.ArrayList<>();
            String[] letters = { "A", "B", "C", "D" };

            int idx = 1;
            for (QuizQuestion q : questions) {
                var qPar = new com.lowagie.text.Paragraph("Câu " + idx + ". " + q.getContent(), questionFont);
                qPar.setSpacingBefore(10);
                qPar.setSpacingAfter(6);
                document.add(qPar);

                List<QuizOption> options = quizOptionRepository.findByQuizQuestion_Id(q.getId());
                StringBuilder correctLetters = new StringBuilder();
                for (int i = 0; i < options.size(); i++) {
                    QuizOption opt = options.get(i);
                    String letter = i < letters.length ? letters[i] : String.valueOf(i + 1);
                    boolean isCorrect = Boolean.TRUE.equals(opt.getIsCorrect());
                    if (isCorrect) {
                        if (correctLetters.length() > 0) correctLetters.append(", ");
                        correctLetters.append(letter);
                    }
                    var optPar = new com.lowagie.text.Paragraph(
                            "   " + letter + ". " + opt.getContent(),
                            cheatsheet && isCorrect ? correctFont : optionFont);
                    document.add(optPar);
                }
                answerKey.add("Câu " + idx + ": " + correctLetters);
                idx++;
            }

            if (!cheatsheet) {
                document.newPage();
                var keyTitle = new com.lowagie.text.Paragraph("ĐÁP ÁN", titleFont);
                keyTitle.setSpacingAfter(15);
                document.add(keyTitle);
                for (String line : answerKey) {
                    document.add(new com.lowagie.text.Paragraph(line, optionFont));
                }
            }

            document.close();
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("Không sinh được PDF đề thi", e);
        }
    }

    /** A5 — export PDF phía giảng viên (đề của khoá học họ dạy). */
    @Transactional(readOnly = true)
    public byte[] exportQuizPdfAsInstructor(String instructorEmail, Long quizId, boolean cheatsheet) {
        Quiz quiz = quizRepository.findById(quizId)
                .orElseThrow(() -> new ResourceNotFoundException("Quiz", quizId));
        Course course = quiz.getMaterialGeneration().getCourse();
        if (!course.getInstructor().getEmail().equals(instructorEmail)) {
            throw new AccessDeniedDomainException("Ban khong co quyen");
        }
        return exportQuizPdf(quiz, cheatsheet);
    }

    /** A5 — export PDF phía học viên (bộ quiz cá nhân của chính họ). */
    @Transactional(readOnly = true)
    public byte[] exportQuizPdfAsOwner(String userEmail, Long quizId, boolean cheatsheet) {
        Quiz quiz = quizRepository.findById(quizId)
                .orElseThrow(() -> new ResourceNotFoundException("Quiz", quizId));
        if (!quiz.getMaterialGeneration().getUser().getEmail().equals(userEmail)) {
            throw new AccessDeniedDomainException("Ban khong co quyen");
        }
        return exportQuizPdf(quiz, cheatsheet);
    }

    @Transactional
    public void deleteQuestion(String instructorEmail, Long questionId) {
        QuizQuestion question = quizQuestionRepository.findById(questionId)
                .orElseThrow(() -> new ResourceNotFoundException("QuizQuestion", questionId));
        Course course = question.getQuiz().getMaterialGeneration().getCourse();
        if (!course.getInstructor().getEmail().equals(instructorEmail)) {
            throw new AccessDeniedDomainException("Ban khong co quyen");
        }
        
        Quiz quiz = question.getQuiz();
        
        List<QuizOption> options = quizOptionRepository.findByQuizQuestion_Id(questionId);
        quizOptionRepository.deleteAll(options);
        quizQuestionRepository.delete(question);
        
        if (quiz.getQuestionCount() != null && quiz.getQuestionCount() > 0) {
            quiz.setQuestionCount(quiz.getQuestionCount() - 1);
            quizRepository.save(quiz);
        }
    }

    @Transactional
    public void updatePersonalQuestion(String userEmail, Long questionId, com.lms.material.dto.QuizDto.QuestionUpdateReq req) {
        QuizQuestion question = quizQuestionRepository.findById(questionId)
                .orElseThrow(() -> new ResourceNotFoundException("QuizQuestion", questionId));
        if (!question.getQuiz().getMaterialGeneration().getUser().getEmail().equals(userEmail)) {
            throw new AccessDeniedDomainException("Ban khong co quyen");
        }
        if (question.getQuiz().getIsOfficial() != null && question.getQuiz().getIsOfficial()) {
            throw new AccessDeniedDomainException("Khong the sua cau hoi cua hoc lieu Official");
        }
        
        question.setContent(req.content());
        question.setIsMultipleChoice(req.isMultipleChoice() != null ? req.isMultipleChoice() : false);
        if (req.topicTag() != null && !req.topicTag().isBlank()) {
            question.setTopicTag(req.topicTag().trim().toLowerCase());
        } else {
            question.setTopicTag(null);
        }
        question.setVideoTimestamp(req.videoTimestamp());
        question.setReferenceLessonId(req.referenceLessonId());
        quizQuestionRepository.save(question);
        
        List<QuizOption> existingOptions = quizOptionRepository.findByQuizQuestion_Id(questionId);
        quizOptionRepository.deleteAll(existingOptions);
        
        if (req.options() != null) {
            for (var optReq : req.options()) {
                QuizOption opt = new QuizOption();
                opt.setQuizQuestion(question);
                opt.setContent(optReq.content());
                opt.setIsCorrect(optReq.isCorrect());
                quizOptionRepository.save(opt);
            }
        }
    }

    @Transactional
    public void addPersonalQuestion(String userEmail, Long materialId, com.lms.material.dto.QuizDto.QuestionUpdateReq req) {
        Quiz quiz = quizRepository.findByMaterialGeneration_IdAndIsDeletedFalse(materialId)
                .orElseThrow(() -> new ResourceNotFoundException("Quiz", materialId));
        if (!quiz.getMaterialGeneration().getUser().getEmail().equals(userEmail)) {
            throw new AccessDeniedDomainException("Ban khong co quyen");
        }
        if (quiz.getIsOfficial() != null && quiz.getIsOfficial()) {
            throw new AccessDeniedDomainException("Khong the them cau hoi vao hoc lieu Official");
        }

        long maxOrder = quizQuestionRepository.findByQuiz_IdOrderByDisplayOrderAsc(quiz.getId())
                .stream()
                .mapToLong(QuizQuestion::getDisplayOrder)
                .max()
                .orElse(0);

        QuizQuestion question = new QuizQuestion();
        question.setQuiz(quiz);
        question.setContent(req.content());
        question.setIsMultipleChoice(req.isMultipleChoice() != null ? req.isMultipleChoice() : false);
        if (req.topicTag() != null && !req.topicTag().isBlank()) {
            question.setTopicTag(req.topicTag().trim().toLowerCase());
        } else {
            question.setTopicTag(null);
        }
        question.setVideoTimestamp(req.videoTimestamp());
        question.setReferenceLessonId(req.referenceLessonId());
        question.setDisplayOrder((int) maxOrder + 1);
        quizQuestionRepository.save(question);

        if (req.options() != null) {
            for (var optReq : req.options()) {
                QuizOption opt = new QuizOption();
                opt.setQuizQuestion(question);
                opt.setContent(optReq.content());
                opt.setIsCorrect(optReq.isCorrect());
                quizOptionRepository.save(opt);
            }
        }

        if (quiz.getQuestionCount() != null) {
            quiz.setQuestionCount(quiz.getQuestionCount() + 1);
        } else {
            quiz.setQuestionCount(1);
        }
        quizRepository.save(quiz);
    }

    @Transactional
    public void deletePersonalQuestion(String userEmail, Long questionId) {
        QuizQuestion question = quizQuestionRepository.findById(questionId)
                .orElseThrow(() -> new ResourceNotFoundException("QuizQuestion", questionId));
        if (!question.getQuiz().getMaterialGeneration().getUser().getEmail().equals(userEmail)) {
            throw new AccessDeniedDomainException("Ban khong co quyen");
        }
        if (question.getQuiz().getIsOfficial() != null && question.getQuiz().getIsOfficial()) {
            throw new AccessDeniedDomainException("Khong the xoa cau hoi cua hoc lieu Official");
        }
        
        Quiz quiz = question.getQuiz();
        
        List<QuizOption> options = quizOptionRepository.findByQuizQuestion_Id(questionId);
        quizOptionRepository.deleteAll(options);
        quizQuestionRepository.delete(question);
        
        if (quiz.getQuestionCount() != null && quiz.getQuestionCount() > 0) {
            quiz.setQuestionCount(quiz.getQuestionCount() - 1);
            quizRepository.save(quiz);
        }
    }

    public QuizAttemptDto.StartRes startAttempt(String studentEmail, Long quizId) {
        return startAttempt(studentEmail, quizId, null);
    }

    /** C3 — thông tin bài thi chính thức cho màn "trước khi làm"; cùng điều kiện truy cập với {@link #startAttempt}. */
    @Transactional(readOnly = true)
    public QuizAttemptDto.QuizInfoRes getQuizInfo(String studentEmail, Long quizId) {
        User student = userRepository.findByEmail(studentEmail)
                .orElseThrow(() -> new ResourceNotFoundException("User", studentEmail));
        Quiz quiz = quizRepository.findById(quizId)
                .orElseThrow(() -> new ResourceNotFoundException("Khong tim thay bai Quiz chinh thuc", quizId));
        if (!Boolean.TRUE.equals(quiz.getIsOfficial())) {
            throw new AccessDeniedDomainException("Bai thi nay khong phai la bai thi chinh thuc");
        }
        Long courseId = quiz.getMaterialGeneration().getCourse().getId();
        if (!enrollmentRepository.existsByUser_IdAndCourse_Id(student.getId(), courseId)) {
            throw new AccessDeniedDomainException("Ban can dang ky khoa hoc nay de lam bai Quiz");
        }
        String title = quiz.getMaterialGeneration().getTitle();
        Integer count = quiz.getRandomPickCount() != null && quiz.getRandomPickCount() > 0
                ? quiz.getRandomPickCount()
                : quiz.getQuestionCount();
        return new QuizAttemptDto.QuizInfoRes(
                quiz.getId(),
                title,
                count,
                quiz.getDurationMinutes(),
                quiz.getMaxAttempts(),
                quiz.getStartTime() == null ? null : quiz.getStartTime().toString(),
                quiz.getEndTime() == null ? null : quiz.getEndTime().toString(),
                Boolean.TRUE.equals(quiz.getIsProctored()));
    }

    /** {@code clientPlatform}: giá trị header {@code X-Client-Platform} ("mobile" từ ứng dụng; thiếu/khác = WEB). */
    @Transactional
    public QuizAttemptDto.StartRes startAttempt(String studentEmail, Long quizId, String clientPlatform) {
        User student = userRepository.findByEmail(studentEmail)
                .orElseThrow(() -> new ResourceNotFoundException("User", studentEmail));
        
        Quiz quiz = quizRepository.findById(quizId)
                .orElseThrow(() -> new ResourceNotFoundException("Khong tim thay bai Quiz chinh thuc", quizId));

        if (!quiz.getIsOfficial()) {
            throw new AccessDeniedDomainException("Bai thi nay khong phai la bai thi chinh thuc");
        }
        
        Long courseId = quiz.getMaterialGeneration().getCourse().getId();
        if (!enrollmentRepository.existsByUser_IdAndCourse_Id(student.getId(), courseId)) {
            throw new AccessDeniedDomainException("Ban can dang ky khoa hoc nay de lam bai Quiz");
        }
                
        // Kiểm tra khung giờ mở/đóng thi sẽ được dời xuống sau khi check ongoing attempt
        LocalDateTime now = LocalDateTime.now();
        
        // Tìm xem có attempt nào đang làm dở (IN_PROGRESS) không
        QuizAttempt ongoingAttempt = quizAttemptRepository.findFirstByUser_EmailAndQuiz_IdAndStatusOrderByCreatedAtDesc(studentEmail, quiz.getId(), "IN_PROGRESS");
        
        if (ongoingAttempt != null) {
            // Kiểm tra xem attempt này đã hết giờ chưa (dựa vào createdAt + duration)
            if (quiz.getDurationMinutes() != null) {
                LocalDateTime expireTime = ongoingAttempt.getCreatedAt().plusMinutes(quiz.getDurationMinutes());
                if (now.isAfter(expireTime)) {
                    // Đã hết giờ, tự động đánh dấu hoàn thành với điểm 0
                    ongoingAttempt.setStatus("COMPLETED");
                    ongoingAttempt.setSubmittedAt(now);
                    quizAttemptRepository.save(ongoingAttempt);
                    ongoingAttempt = null; // Bỏ qua, tiếp tục tạo attempt mới nếu còn lượt
                }
            }
        }

        // Nếu vẫn còn ongoingAttempt hợp lệ, trả về ngay để sinh viên làm tiếp
        if (ongoingAttempt != null) {
            List<QuizAttemptDto.QuestionDto> questionDtos = new ArrayList<>();
            List<QuizAnswer> answers = quizAnswerRepository.findByQuizAttempt_Id(ongoingAttempt.getId());
            for (QuizAnswer ans : answers) {
                QuizQuestion q = ans.getQuizQuestion();
                List<QuizOption> options = quizOptionRepository.findByQuizQuestion_Id(q.getId());
                List<QuizAttemptDto.OptionDto> optionDtos = options.stream()
                        .map(o -> new QuizAttemptDto.OptionDto(o.getId(), o.getContent()))
                        .collect(Collectors.toList());
                questionDtos.add(new QuizAttemptDto.QuestionDto(q.getId(), q.getContent(), q.getDisplayOrder(), Boolean.TRUE.equals(q.getIsMultipleChoice()), optionDtos));
            }
            return new QuizAttemptDto.StartRes(
                    ongoingAttempt.getId(), 
                    quiz.getId(), 
                    questionDtos,
                    quiz.getIsProctored(),
                    quiz.getMaxViolations(),
                    quiz.getDurationMinutes(),
                    ongoingAttempt.getCreatedAt(),
                    ongoingAttempt.getViolationCount(),
                    remainingSeconds(quiz, ongoingAttempt)
            );
        }

        // BÂY GIỜ mới kiểm tra khung giờ mở/đóng thi cho attempt mới
        if (quiz.getStartTime() != null && now.isBefore(quiz.getStartTime())) {
            throw new AccessDeniedDomainException("Bai thi chua mo. Thoi gian mo: " + quiz.getStartTime());
        }
        if (quiz.getEndTime() != null && now.isAfter(quiz.getEndTime())) {
            throw new AccessDeniedDomainException("Bai thi da ket thuc vao luc: " + quiz.getEndTime());
        }

        // Kiểm tra số lần thi
        if (quiz.getMaxAttempts() != null) {
            // Kết luận giám sát của giảng viên (kể cả "hủy kết quả") chỉ là ghi nhận, KHÔNG làm đổi số lượt đã làm của học viên.
            long attemptCount = quizAttemptRepository.findByUser_EmailAndQuiz_Id(studentEmail, quiz.getId()).size();
            if (attemptCount >= quiz.getMaxAttempts()) {
                throw new AccessDeniedDomainException("Ban da het so luot lam bai thi nay (" + quiz.getMaxAttempts() + " luot)");
            }
        }
        
        List<QuizQuestion> allQuestions = quizQuestionRepository.findByQuiz_IdOrderByDisplayOrderAsc(quiz.getId());
        Collections.shuffle(allQuestions);
        
        int pickCount = quiz.getRandomPickCount() != null ? quiz.getRandomPickCount() : allQuestions.size();
        List<QuizQuestion> selectedQuestions = allQuestions.stream().limit(pickCount).collect(Collectors.toList());
        
        QuizAttempt attempt = new QuizAttempt();
        attempt.setQuiz(quiz);
        attempt.setUser(student);
        attempt.setScore(BigDecimal.ZERO);
        attempt.setTotalQuestions(selectedQuestions.size());
        attempt.setCorrectCount(0);
        attempt.setSubmittedAt(LocalDateTime.now());
        attempt.setStatus("IN_PROGRESS");
        attempt.setClientPlatform("mobile".equalsIgnoreCase(clientPlatform == null ? "" : clientPlatform.strip()) ? "MOBILE" : "WEB");
        attempt = quizAttemptRepository.save(attempt);
        
        List<QuizAttemptDto.QuestionDto> questionDtos = new ArrayList<>();
        
        for (QuizQuestion q : selectedQuestions) {
            QuizAnswer answer = new QuizAnswer();
            answer.setQuizAttempt(attempt);
            answer.setQuizQuestion(q);
            quizAnswerRepository.save(answer);
            
            List<QuizOption> options = quizOptionRepository.findByQuizQuestion_Id(q.getId());
            List<QuizAttemptDto.OptionDto> optionDtos = options.stream()
                    .map(o -> new QuizAttemptDto.OptionDto(o.getId(), o.getContent()))
                    .collect(Collectors.toList());
                    
            questionDtos.add(new QuizAttemptDto.QuestionDto(q.getId(), q.getContent(), q.getDisplayOrder(), Boolean.TRUE.equals(q.getIsMultipleChoice()), optionDtos));
        }
        
        return new QuizAttemptDto.StartRes(
                attempt.getId(), 
                quiz.getId(), 
                questionDtos,
                quiz.getIsProctored(),
                quiz.getMaxViolations(),
                quiz.getDurationMinutes(),
                attempt.getCreatedAt(),
                attempt.getViolationCount(),
                remainingSeconds(quiz, attempt)
        );
    }

    /** Khoảng nới sau khi hết giờ: bù thời gian truyền mạng cho lượt tự nộp ở giây cuối. */
    private static final Duration SUBMIT_GRACE = Duration.ofMinutes(2);

    /** Số giây còn lại của lượt thi theo đồng hồ máy chủ; null nếu bài không giới hạn giờ. */
    private static Integer remainingSeconds(Quiz quiz, QuizAttempt attempt) {
        Integer minutes = quiz.getDurationMinutes();
        if (minutes == null) return null;
        if (attempt.getCreatedAt() == null) return minutes * 60; // lượt vừa tạo, chưa có mốc
        long left = Duration.between(LocalDateTime.now(), attempt.getCreatedAt().plusMinutes(minutes)).getSeconds();
        return (int) Math.max(0, left);
    }

    private static boolean isPastDeadline(QuizAttempt attempt) {
        Integer minutes = attempt.getQuiz().getDurationMinutes();
        return minutes != null && minutes > 0 && attempt.getCreatedAt() != null
                && LocalDateTime.now().isAfter(attempt.getCreatedAt().plusMinutes(minutes).plus(SUBMIT_GRACE));
    }


    @Transactional
    public QuizAttemptDto.SubmitRes submitAttempt(String studentEmail, Long attemptId, QuizAttemptDto.SubmitReq req) {
        QuizAttempt attempt = quizAttemptRepository.findById(attemptId)
                .orElseThrow(() -> new ResourceNotFoundException("QuizAttempt", attemptId));
        
        if (!attempt.getUser().getEmail().equals(studentEmail)) {
            throw new AccessDeniedDomainException("Ban khong co quyen nop bai thi nay");
        }
        
        if ("COMPLETED".equals(attempt.getStatus())) {
            throw new AccessDeniedDomainException("Bai thi nay da duoc nop");
        }
        
        boolean isArchived = false;
        if (Boolean.TRUE.equals(attempt.getQuiz().getIsDeleted())) {
            if (attempt.getQuiz().getDeletedAt() != null && attempt.getCreatedAt() != null) {
                long createdMillis = attempt.getCreatedAt().atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
                long deletedMillis = attempt.getQuiz().getDeletedAt().atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
                if (createdMillis < deletedMillis) {
                    isArchived = true;
                } else {
                    throw new com.lms.common.exception.ResourceGoneException("Bài tập này đã được giảng viên thu hồi.");
                }
            } else {
                throw new com.lms.common.exception.ResourceGoneException("Bài tập này đã được giảng viên thu hồi.");
            }
        }
        
        // Máy chủ tự kiểm hạn giờ, không tin đồng hồ trình duyệt. Nộp muộn: đóng lượt thi với 0 điểm
        // (cùng cách startAttempt xử lý lượt dở dang đã hết giờ), không chấm các đáp án gửi kèm.
        if (isPastDeadline(attempt)) {
            attempt.setStatus("COMPLETED");
            attempt.setSubmittedAt(LocalDateTime.now());
            attempt.setScore(BigDecimal.ZERO);
            attempt.setCorrectCount(0);
            quizAttemptRepository.save(attempt);
            log.info("Bài thi nộp quá hạn, không tính điểm: attemptId={}", attemptId);
            return new QuizAttemptDto.SubmitRes(attemptId, BigDecimal.ZERO, 0, attempt.getTotalQuestions(), List.of(),
                    isArchived, null, null, true);
        }

        List<QuizAnswer> answers = quizAnswerRepository.findByQuizAttempt_Id(attemptId);
        int correctCount = 0;
        
        List<QuizAttemptDto.AnswerDetailDto> details = new ArrayList<>();
        boolean allowReview = Boolean.TRUE.equals(attempt.getQuiz().getAllowReview());
        
        for (QuizAnswer answer : answers) {
            List<Long> selectedOptionIds = req.answers().get(answer.getQuizQuestion().getId());
            
            List<QuizOption> correctOpts = quizOptionRepository.findByQuizQuestion_Id(answer.getQuizQuestion().getId())
                    .stream().filter(o -> Boolean.TRUE.equals(o.getIsCorrect())).toList();
            List<Long> correctOptionIds = correctOpts.stream().map(QuizOption::getId).toList();
            
            boolean isCorrect = false;
            if (selectedOptionIds != null && !selectedOptionIds.isEmpty()) {
                String idsStr = selectedOptionIds.stream().map(String::valueOf).collect(Collectors.joining(","));
                answer.setSelectedOptionIds(idsStr);
                
                // Logic: ALL OR NOTHING for all question types.
                if (selectedOptionIds.size() == correctOptionIds.size() && selectedOptionIds.containsAll(correctOptionIds)) {
                    isCorrect = true;
                }
            } else {
                answer.setSelectedOptionIds("");
            }
            
            answer.setIsCorrect(isCorrect);
            if (isCorrect) {
                correctCount++;
            }
            quizAnswerRepository.save(answer);
            
            List<QuizAttemptDto.OptionDto> options = quizOptionRepository.findByQuizQuestion_Id(answer.getQuizQuestion().getId())
                    .stream().map(o -> new QuizAttemptDto.OptionDto(o.getId(), o.getContent())).toList();
                    
            details.add(new QuizAttemptDto.AnswerDetailDto(
                    answer.getQuizQuestion().getId(),
                    answer.getQuizQuestion().getContent(),
                    answer.getQuizQuestion().getTopicTag(),
                    answer.getQuizQuestion().getVideoTimestamp(),
                    answer.getQuizQuestion().getReferenceLessonId(),
                    selectedOptionIds != null ? selectedOptionIds : new ArrayList<>(),
                    allowReview ? correctOptionIds : null, // Ẩn đáp án đúng nếu allowReview = false
                    allowReview ? answer.getIsCorrect() : null, // Ẩn kết quả Đúng/Sai nếu allowReview = false
                    options
            ));
        }
        
        attempt.setCorrectCount(correctCount);
        BigDecimal score = BigDecimal.valueOf((double) correctCount / attempt.getTotalQuestions() * 10.0);
        attempt.setScore(score);

        // Ranking cộng đồng — chỉ cộng XP lần ĐẦU TIÊN pass 1 quiz chính thức (BR-QUIZ-01 cho
        // làm lại không giới hạn, không được cộng XP mỗi lần pass lại cùng 1 quiz). Phải đọc
        // lịch sử TRƯỚC khi lưu attempt hiện tại (status vẫn còn "IN_PROGRESS" trong DB lúc này).
        boolean isOfficialQuiz = Boolean.TRUE.equals(attempt.getQuiz().getIsOfficial());
        boolean passedThisAttempt = score.compareTo(QUIZ_PASS_SCORE) >= 0;
        boolean alreadyPassedBefore = isOfficialQuiz && passedThisAttempt
                && quizAttemptRepository.findByUser_EmailAndQuiz_Id(studentEmail, attempt.getQuiz().getId()).stream()
                        .anyMatch(a -> !a.getId().equals(attempt.getId()) && "COMPLETED".equals(a.getStatus())
                                // Tính cả điểm máy chấm: lượt từng đạt rồi bị giảng viên hạ/hủy điểm đã được cộng XP rồi.
                                && ((a.getScore() != null && a.getScore().compareTo(QUIZ_PASS_SCORE) >= 0)
                                        || (a.getOriginalScore() != null && a.getOriginalScore().compareTo(QUIZ_PASS_SCORE) >= 0)));

        attempt.setStatus("COMPLETED");
        attempt.setSubmittedAt(LocalDateTime.now());
        quizAttemptRepository.save(attempt);
        eventPublisher.publishEvent(new com.lms.enrollment.event.LessonCompletedEvent(this, attempt.getUser().getId(), java.time.Instant.now()));

        if (isOfficialQuiz && passedThisAttempt && !alreadyPassedBefore) {
            xpService.award(attempt.getUser().getId(), XpService.OFFICIAL_QUIZ_PASSED_XP,
                    "QUIZ_PASSED:" + attempt.getQuiz().getId());
        }

        // A2 (UpComming_Plan.md) — Quiz chính thức giờ chiếm 30% công thức % tiến độ khóa học,
        // nên nộp bài xong phải tính lại ngay, không chỉ lúc xem video mới tính (LessonProgressService).
        if (Boolean.TRUE.equals(attempt.getQuiz().getIsOfficial())) {
            lessonProgressService.recalculateEnrollmentProgress(
                    attempt.getUser(), attempt.getQuiz().getMaterialGeneration().getCourse());
        }

        // UC-ANTICHEAT (25/09/2026) — Composite Risk Scoring: chỉ 1 lần/attempt, lúc nộp bài.
        // Gemini tổng hợp TOÀN BỘ tín hiệu hành vi đã ghi nhận trong quiz_attempt_violations
        // thành 1 nhận định rủi ro có giải thích, thay vì giảng viên chỉ thấy số đếm thô.
        // Lỗi ở đây KHÔNG được làm hỏng việc nộp bài (fail-open, giống mọi tích hợp AI phụ khác
        // trong dự án) — điểm số đã chốt xong ở trên trước khi bước này chạy.
        // Chạy NỀN sau khi commit (không để học viên đợi Gemini lúc nộp bài) — giảng viên chỉ xem
        // nhận định này sau đó, và FE học viên không dùng aiRiskLevel/aiRiskExplanation.
        if (Boolean.TRUE.equals(attempt.getQuiz().getIsProctored())) {
            Long attemptIdForRisk = attempt.getId();
            if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                        new org.springframework.transaction.support.TransactionSynchronization() {
                            @Override
                            public void afterCommit() {
                                java.util.concurrent.CompletableFuture.runAsync(() -> assessRisk(attemptIdForRisk));
                            }
                        });
            } else {
                java.util.concurrent.CompletableFuture.runAsync(() -> assessRisk(attemptIdForRisk));
            }
        }

        return new QuizAttemptDto.SubmitRes(attemptId, score, correctCount, attempt.getTotalQuestions(), details, isArchived,
                attempt.getAiRiskLevel(), attempt.getAiRiskExplanation(), false);
    }

    /** Nhãn tiếng Việt cho từng loại vi phạm — CHỈ dùng để build prompt gửi Gemini ở
     * {@link #assessRisk}, không phải nguồn dữ liệu cho FE (FE có bản nhãn riêng ở
     * {@code VIOLATION_LABEL}, `proctoring/attempts/[attemptId]/page.tsx`). Bug thật (27/09/2026):
     * trước đây gửi thẳng mã enum thô (vd "GAZE_AWAY", "IDLE_TOO_LONG") vào prompt, Gemini lặp lại
     * y nguyên các mã này trong `explanation` — giảng viên đọc thấy tên biến nội bộ thay vì câu
     * chữ dễ hiểu. */
    /** Đồng thời là DANH SÁCH LOẠI VI PHẠM HỢP LỆ: {@link #recordViolation} từ chối loại không có ở đây khi
     * {@code proctoring.violation-types.enforce=true}. Thêm loại mới ở đây là đủ. 7 loại cuối (EYE_GAZE_AWAY đến
     * SPOOF_DETECTED) chuẩn bị sẵn cho giám sát v2 để các đợt sau không phải phát hành lại BE. */
    /** Đuôi nhãn cho tín hiệu thị giác/âm thanh chạy trên trình duyệt: nhãn này vào prompt chấm rủi ro, để Gemini không
     * diễn đạt các gợi ý độ tin cậy thấp thành "bằng chứng trực tiếp" của hành vi gian lận. */
    private static final String HINT_SUFFIX = " (tín hiệu gợi ý từ camera/mic, chưa được xác minh)";

    private static final Map<String, String> VIOLATION_LABEL_VI = Map.ofEntries(
            Map.entry("TAB_SWITCH", "Chuyển tab"),
            Map.entry("WINDOW_BLUR", "Chuyển cửa sổ/ứng dụng khác"),
            Map.entry("FULLSCREEN_EXIT", "Thoát chế độ toàn màn hình"),
            Map.entry("NO_FACE", "Không thấy khuôn mặt"),
            Map.entry("MULTIPLE_FACES", "Phát hiện nhiều người"),
            Map.entry("HEAD_TURNED", "Quay đầu sang 1 bên"),
            Map.entry("GAZE_AWAY", "Ánh mắt rời màn hình"),
            Map.entry("GAZE_UNKNOWN", "Không xác định được hướng nhìn" + HINT_SUFFIX),
            Map.entry("AUDIO_VOICE_DETECTED", "Phát hiện giọng nói kéo dài"),
            Map.entry("DEVTOOLS_OPEN", "Mở công cụ nhà phát triển (DevTools)"),
            Map.entry("COPY_PASTE_BLOCKED", "Cố gắng copy/paste hoặc chuột phải"),
            Map.entry("IDLE_TOO_LONG", "Không tương tác quá lâu"),
            Map.entry("SCREENSHOT", "Chụp hoặc quay màn hình"),
            Map.entry("EYE_GAZE_AWAY", "Ánh mắt rời màn hình (đo mống mắt)" + HINT_SUFFIX),
            Map.entry("TALKING_DETECTED", "Mấp máy môi kèm giọng nói" + HINT_SUFFIX),
            Map.entry("LIP_MOVEMENT", "Mấp máy môi không có tiếng" + HINT_SUFFIX),
            Map.entry("PHONE_DETECTED", "Phát hiện vật giống điện thoại" + HINT_SUFFIX),
            Map.entry("BOOK_DETECTED", "Phát hiện vật giống sách/tài liệu" + HINT_SUFFIX),
            Map.entry("SOUND_DETECTED", "Có âm thanh bất thường nhưng không thấy môi mấp máy" + HINT_SUFFIX),
            Map.entry("IDENTITY_MISMATCH", "Khuôn mặt không khớp hồ sơ"),
            Map.entry("SPOOF_DETECTED", "Nghi dùng ảnh/video giả mặt")
    );

    /** Xem docblock ở lời gọi trong {@link #submitAttempt}. */
    private void assessRisk(Long attemptId) {
        try {
            QuizAttempt attempt = quizAttemptRepository.findById(attemptId).orElse(null);
            if (attempt == null) {
                return;
            }
            List<QuizAttemptViolation> violations = quizAttemptViolationRepository.findByAttempt_IdOrderByCreatedAtAsc(attempt.getId());
            Map<String, Long> violationCounts = violations.stream()
                    .collect(Collectors.groupingBy(
                            v -> VIOLATION_LABEL_VI.getOrDefault(v.getType(), v.getType()),
                            Collectors.counting()));

            long durationSec = attempt.getCreatedAt() != null
                    ? java.time.Duration.between(attempt.getCreatedAt(), LocalDateTime.now()).getSeconds()
                    : 0;

            Map<String, Object> payload = Map.of(
                    "violation_counts", violationCounts,
                    "duration_sec", durationSec,
                    "question_count", attempt.getTotalQuestions()
            );

            Map res = restTemplate.postForObject(aiWorkerConfig.getBaseUrl() + "/api/v1/proctoring/assess-risk", payload, Map.class);
            if (res != null) {
                attempt.setAiRiskLevel((String) res.get("risk_level"));
                attempt.setAiRiskExplanation((String) res.get("explanation"));
                quizAttemptRepository.save(attempt);
            }
        } catch (Exception e) {
            // Fail-open — xem docblock lời gọi.
            log.warn("assessRisk thất bại cho attempt {}: {}", attemptId, SafeErrors.scrub(e));
        }
    }

    /** UC-ANTICHEAT — ghi nhận 1 vi phạm rời rạc (rule-based, tức thời) trong lúc làm bài. Nguồn
     * thật thay cho {@code localStorage} trước đây (client-trust, mất sạch khi đóng tab). */
    @Transactional
    public QuizAttemptDto.ViolationRes recordViolation(String studentEmail, Long attemptId, QuizAttemptDto.ViolationReq req) {
        return recordViolation(studentEmail, attemptId, req, "CLIENT");
    }

    /** {@code detail} do trình duyệt/ứng dụng gửi lên nên không tin được: cắt ngắn để không thể nhồi một đoạn văn dài
     * giả làm "lời giải thích của AI". Màn giảng viên hiển thị kèm nhãn nguồn ({@code source}). */
    static final int MAX_VIOLATION_DETAIL = 500;

    private QuizAttemptDto.ViolationRes recordViolation(String studentEmail, Long attemptId, QuizAttemptDto.ViolationReq req, String source) {
        // Whitelist loại vi phạm (trước đây nhận mọi chuỗi). Tắt nhanh bằng PROCTORING_VIOLATION_TYPES_ENFORCE=false.
        if (proctoringSettings.isViolationTypesEnforce()
                && (req.type() == null || !VIOLATION_LABEL_VI.containsKey(req.type()))) {
            throw new com.lms.common.exception.InvalidRequestException("Loại vi phạm không được hỗ trợ.");
        }
        // PESSIMISTIC_WRITE — nhiều nguồn (event rời rạc từ FE + quét webcam định kỳ) có thể gọi
        // gần như đồng thời cho cùng 1 attempt; khoá dòng để đọc-cộng-ghi violationCount bên dưới
        // không bị lost-update.
        QuizAttempt attempt = quizAttemptRepository.findByIdForUpdate(attemptId)
                .orElseThrow(() -> new ResourceNotFoundException("QuizAttempt", attemptId));
        if (!attempt.getUser().getEmail().equals(studentEmail)) {
            throw new AccessDeniedDomainException("Ban khong co quyen ghi nhan vi pham cho bai thi nay");
        }
        if (!"IN_PROGRESS".equals(attempt.getStatus())) {
            // Bài đã nộp — không còn gì để ghi nhận, tránh vi phạm "ma" tới muộn.
            return new QuizAttemptDto.ViolationRes(attempt.getViolationCount(), attempt.getQuiz().getMaxViolations(), false);
        }

        // Chống ghi dồn: cùng 1 loại vi phạm trong cửa sổ ngắn chỉ ghi 1 lần (một sự kiện kéo dài, hoặc client lỗi
        // gửi lặp, không được làm đầy hồ sơ hay đẩy học viên tới ngưỡng tự nộp bài).
        int dedupeSec = proctoringSettings.getViolationDedupeSeconds();
        if (dedupeSec > 0) {
            var last = quizAttemptViolationRepository.findFirstByAttempt_IdAndTypeOrderByCreatedAtDesc(attemptId, req.type());
            if (last.isPresent() && last.get().getCreatedAt() != null
                    && java.time.Duration.between(last.get().getCreatedAt(), LocalDateTime.now()).getSeconds() < dedupeSec) {
                return new QuizAttemptDto.ViolationRes(attempt.getViolationCount(), attempt.getQuiz().getMaxViolations(), false);
            }
        }

        QuizAttemptViolation violation = new QuizAttemptViolation();
        violation.setAttempt(attempt);
        violation.setType(req.type());
        String rawDetail = req.detail();
        violation.setDetail(rawDetail != null && rawDetail.length() > MAX_VIOLATION_DETAIL
                ? rawDetail.substring(0, MAX_VIOLATION_DETAIL) : rawDetail);
        violation.setSource(source);
        violation.setOffsetSec(req.clientOffsetSec());
        quizAttemptViolationRepository.save(violation);

        // Loại "chỉ ghi nhận" (tín hiệu thị giác mới, chưa hiệu chỉnh): giảng viên vẫn thấy trong video/danh sách và AI
        // chấm rủi ro vẫn tính, nhưng KHÔNG cộng số đếm để 1 lần báo nhầm không làm học viên bị tự nộp bài.
        if (proctoringSettings.isAdvisory(req.type())) {
            return new QuizAttemptDto.ViolationRes(attempt.getViolationCount(), attempt.getQuiz().getMaxViolations(), false);
        }

        int newCount = attempt.getViolationCount() + 1;
        attempt.setViolationCount(newCount);
        quizAttemptRepository.save(attempt);

        Integer maxViolations = attempt.getQuiz().getMaxViolations();
        boolean shouldAutoSubmit = maxViolations != null && newCount >= maxViolations;
        return new QuizAttemptDto.ViolationRes(newCount, maxViolations, shouldAutoSubmit);
    }

    /** Bộ đếm khung hình theo lượt thi: {tổng số đã nhận, thời điểm nhận gần nhất (ms)}. Nằm trong bộ nhớ nên mất khi
     * khởi động lại — chấp nhận được vì đây chỉ là van chống lạm dụng chi phí Gemini, không phải dữ liệu nghiệp vụ. */
    private final java.util.concurrent.ConcurrentHashMap<Long, long[]> frameCounters = new java.util.concurrent.ConcurrentHashMap<>();

    private boolean frameQuotaAllows(Long attemptId) {
        long nowMs = System.currentTimeMillis();
        if (frameCounters.size() > 2000) {
            frameCounters.values().removeIf(v -> nowMs - v[1] > 6 * 3_600_000L);
        }
        boolean[] allowed = {false};
        frameCounters.compute(attemptId, (id, v) -> {
            long[] cur = v == null ? new long[] {0, 0} : v;
            boolean tooMany = cur[0] >= proctoringSettings.getFrameMaxPerAttempt();
            boolean tooFast = cur[1] > 0 && nowMs - cur[1] < proctoringSettings.getFrameMinIntervalMs();
            if (!tooMany && !tooFast) {
                cur[0]++;
                cur[1] = nowMs;
                allowed[0] = true;
            }
            return cur;
        });
        return allowed[0];
    }

    /** UC-ANTICHEAT — xác minh khung hình webcam bằng Gemini Vision thật (đếm người + đánh giá
     * hướng nhìn), gọi đồng bộ AI-worker đúng khuôn {@link #explainWrongAnswer}. Bất thường thì
     * ghi nhận luôn qua {@link #recordViolation} — dùng chung 1 đường ghi nhận, không tách logic. */
    // KHÔNG đặt @Transactional ở đây: lời gọi Gemini mất 1–3 giây, nếu nằm trong giao dịch sẽ giữ 1 kết nối DB
    // (pool mặc định 20) suốt thời gian chờ. Chia 3 bước: (1) giao dịch ngắn kiểm tra quyền, (2) gọi AI-worker
    // ngoài giao dịch, (3) giao dịch ngắn ghi vi phạm. `recordViolation` là @Transactional nhưng gọi nội bộ qua
    // `this` không đi qua proxy, nên bước 3 phải bọc bằng TransactionTemplate.
    public QuizAttemptDto.ProctorFrameRes analyzeProctorFrame(String studentEmail, Long attemptId, QuizAttemptDto.ProctorFrameReq req) {
        int[] counts = transactionTemplate.execute(status -> {
            QuizAttempt attempt = quizAttemptRepository.findById(attemptId)
                    .orElseThrow(() -> new ResourceNotFoundException("QuizAttempt", attemptId));
            if (!attempt.getUser().getEmail().equals(studentEmail)) {
                throw new AccessDeniedDomainException("Ban khong co quyen gui khung hinh cho bai thi nay");
            }
            if (!Boolean.TRUE.equals(attempt.getQuiz().getIsProctored())) {
                throw new AccessDeniedDomainException("Bai thi nay khong bat giam sat AI");
            }
            Integer max = attempt.getQuiz().getMaxViolations();
            return new int[] {attempt.getViolationCount(), max == null ? -1 : max};
        });
        Integer currentCount = counts[0];
        Integer maxViolationsNow = counts[1] < 0 ? null : counts[1];

        if (!proctoringSettings.isFrameAnalysisEnabled()) {
            // Mặc định không phân tích ảnh webcam (riêng tư): bỏ qua, không gọi AI-worker, không tính là vi phạm.
            return new QuizAttemptDto.ProctorFrameRes(null, null, false, currentCount, maxViolationsNow, false);
        }

        if (!frameQuotaAllows(attemptId)) {
            // Vượt hạn mức khung hình của lượt thi (hoặc gửi quá dày): bỏ qua, không tốn lời gọi Gemini.
            return new QuizAttemptDto.ProctorFrameRes(null, null, false, currentCount, maxViolationsNow, false);
        }

        Map<String, Object> payload = Map.of("image_base64", req.imageBase64(), "mime_type", req.mimeType());
        Map res = proctoringFrameClient.analyze(payload);
        if (res == null) {
            // Hết chỗ đồng thời / quá thời gian / AI-worker lỗi — không tính là vi phạm (fail-open), bỏ qua lượt quét này.
            return new QuizAttemptDto.ProctorFrameRes(null, null, false, currentCount, maxViolationsNow, false);
        }

        Integer personCount = res != null && res.get("person_count") != null ? ((Number) res.get("person_count")).intValue() : null;
        String gazeDirection = res != null ? (String) res.get("gaze_direction") : null;

        // "unknown" = Gemini không xác định được hướng nhìn (ảnh mờ, ngược sáng...) — KHÔNG phải bằng chứng rời mắt.
        // Trước đây bị tính thành GAZE_AWAY (cộng số đếm); giờ chỉ ghi dạng gợi ý GAZE_UNKNOWN khi có đúng 1 người.
        boolean gazeUnknown = "unknown".equalsIgnoreCase(gazeDirection);
        boolean gazeAway = gazeDirection != null && !"screen".equals(gazeDirection) && !gazeUnknown;
        boolean peopleWrong = personCount != null && personCount != 1;
        boolean flagged = peopleWrong || gazeAway || gazeUnknown;
        if (!flagged) {
            return new QuizAttemptDto.ProctorFrameRes(personCount, gazeDirection, false, currentCount, maxViolationsNow, false);
        }

        String type = personCount != null && personCount == 0 ? "NO_FACE"
                : personCount != null && personCount > 1 ? "MULTIPLE_FACES"
                : gazeAway ? "GAZE_AWAY"
                : "GAZE_UNKNOWN";
        // BUG THẬT (26/09/2026): trước đây `detail` chỉ lưu chuỗi kỹ thuật thô
        // "person_count=X, gaze_direction=Y" — bỏ phí hẳn `reasoning` (câu giải thích tự nhiên)
        // Gemini đã trả về, trong khi đây chính là phần "phân tích chi tiết của AI" giảng viên
        // muốn đọc khi mở rộng từng dòng vi phạm (giống cách Gia sư AI trích dẫn kèm giải thích).
        String reasoning = res.get("reasoning") != null ? String.valueOf(res.get("reasoning")) : null;
        String detail = reasoning != null && !reasoning.isBlank() ? reasoning
                : "Gemini Vision phát hiện bất thường (person_count=" + personCount + ", gaze_direction=" + gazeDirection + ")";
        QuizAttemptDto.ViolationRes violationRes = transactionTemplate.execute(status -> recordViolation(studentEmail, attemptId,
                new QuizAttemptDto.ViolationReq(type, detail, req.clientOffsetSec()), "FRAME"));

        return new QuizAttemptDto.ProctorFrameRes(personCount, gazeDirection, true,
                violationRes.violationCount(), violationRes.maxViolations(), violationRes.shouldAutoSubmit());
    }

    /** UC-ANTICHEAT — video bằng chứng (màn hình + webcam ghép cạnh nhau, canvas-composite +
     * MediaRecorder phía FE), upload lúc nộp bài xong. Cảnh báo AI chỉ là marker hỗ trợ; video
     * mới là bằng chứng cuối cùng giảng viên xem lại khi có tranh chấp.
     *
     * <p>Key lưu trữ {@code "proctoring/" + attemptId + "/" + UUID + ".webm"} — đúng quy ước đặt
     * tên hiện có của dự án (opaque, KHÔNG bao giờ nhúng tiêu đề bài thi/ngày giờ vào tên file);
     * màn hình giám sát hiển thị tên/ngày giờ từ dữ liệu DB (join qua attempt), không suy ra từ
     * filename. */
    @Transactional
    public void uploadRecording(String studentEmail, Long attemptId, MultipartFile file, Integer durationSec) {
        QuizAttempt attempt = quizAttemptRepository.findById(attemptId)
                .orElseThrow(() -> new ResourceNotFoundException("QuizAttempt", attemptId));
        if (!attempt.getUser().getEmail().equals(studentEmail)) {
            throw new AccessDeniedDomainException("Ban khong co quyen tai video cho bai thi nay");
        }
        if (!Boolean.TRUE.equals(attempt.getQuiz().getIsProctored())) {
            throw new AccessDeniedDomainException("Bai thi nay khong bat giam sat AI");
        }

        String detectedMime;
        try {
            detectedMime = tika.detect(file.getBytes(), file.getOriginalFilename());
        } catch (IOException e) {
            throw new com.lms.common.exception.InvalidRequestException("Khong doc duoc file video. " + SafeErrors.forClient(e));
        }
        if (!detectedMime.startsWith("video/")) {
            throw new com.lms.common.exception.InvalidRequestException("File tai len phai la video, nhan duoc: " + detectedMime);
        }

        // BUG THẬT (26/09/2026, phát hiện lúc test thật trên iPhone Safari): trước đây dùng
        // chính chuỗi Tika trả về (`detectedMime`) để quyết định CẢ đuôi file LẪN Content-Type
        // lưu B2. Nhưng Tika chỉ soi "magic bytes" ở đầu file để đoán mp4/webm — container MP4
        // phân mảnh (fragmented) mà MediaRecorder của Safari tạo ra không theo cấu trúc mux
        // chuẩn (khác ffmpeg), rất dễ soi trượt và rơi về nhánh mặc định "webm" dù bytes thật sự
        // là MP4/H.264. Hậu quả: file lưu đúng bytes MP4 nhưng bị khai .webm + Content-Type
        // video/webm sai, trình duyệt reviewer từ chối phát ("No video with supported format").
        // Fix: chỉ dùng Tika làm hàng rào AN NINH rộng (đã kiểm tra ở trên — phải là video/*),
        // còn đuôi/Content-Type CHÍNH XÁC thì lấy từ tên file gốc FE đặt (`attempt-<id>.mp4`/
        // `.webm` — FE tự tính từ `recorder.mimeType` THẬT của trình duyệt lúc ghi, đáng tin hơn
        // Tika cho trường hợp container lạ này).
        String originalFilename = file.getOriginalFilename();
        String ext = (originalFilename != null && originalFilename.toLowerCase().endsWith(".mp4")) ? "mp4" : "webm";
        String contentType = ext.equals("mp4") ? "video/mp4" : "video/webm";
        String key = "proctoring/" + attemptId + "/" + UUID.randomUUID() + "." + ext;
        String url;
        try (InputStream in = file.getInputStream()) {
            url = storageService.upload(key, in, file.getSize(), contentType);
        } catch (IOException e) {
            throw new com.lms.common.exception.InvalidRequestException("Khong tai duoc video len kho luu tru. " + SafeErrors.forClient(e));
        }

        ProctoringRecording recording = proctoringRecordingRepository.findByAttempt_Id(attemptId)
                .orElseGet(ProctoringRecording::new);
        recording.setAttempt(attempt);
        recording.setVideoUrl(url);
        recording.setDurationSec(durationSec);
        proctoringRecordingRepository.save(recording);
    }

    @Transactional(readOnly = true)
    public QuizAttemptDto.SubmitRes getAttemptDetail(String studentEmail, Long attemptId) {
        QuizAttempt attempt = quizAttemptRepository.findById(attemptId)
                .orElseThrow(() -> new ResourceNotFoundException("QuizAttempt", attemptId));
        
        if (!attempt.getUser().getEmail().equals(studentEmail)) {
            throw new AccessDeniedDomainException("Ban khong co quyen xem bai thi nay");
        }
        
        List<QuizAnswer> answers = quizAnswerRepository.findByQuizAttempt_Id(attemptId);
        List<QuizAttemptDto.AnswerDetailDto> details = new ArrayList<>();
        boolean allowReview = Boolean.TRUE.equals(attempt.getQuiz().getAllowReview());
        
        for (QuizAnswer answer : answers) {
            List<QuizOption> correctOpts = quizOptionRepository.findByQuizQuestion_Id(answer.getQuizQuestion().getId())
                    .stream().filter(o -> Boolean.TRUE.equals(o.getIsCorrect())).toList();
            List<Long> correctOptionIds = correctOpts.stream().map(QuizOption::getId).toList();
            
            List<Long> selectedIds = new ArrayList<>();
            if (answer.getSelectedOptionIds() != null && !answer.getSelectedOptionIds().isEmpty()) {
                selectedIds = java.util.Arrays.stream(answer.getSelectedOptionIds().split(","))
                        .map(Long::parseLong).toList();
            } else if (answer.getSelectedOption() != null) {
                selectedIds.add(answer.getSelectedOption().getId());
            }
                    
            List<QuizAttemptDto.OptionDto> options = quizOptionRepository.findByQuizQuestion_Id(answer.getQuizQuestion().getId())
                    .stream().map(o -> new QuizAttemptDto.OptionDto(o.getId(), o.getContent())).toList();
                    
            details.add(new QuizAttemptDto.AnswerDetailDto(
                    answer.getQuizQuestion().getId(),
                    answer.getQuizQuestion().getContent(),
                    answer.getQuizQuestion().getTopicTag(),
                    answer.getQuizQuestion().getVideoTimestamp(),
                    answer.getQuizQuestion().getReferenceLessonId(),
                    selectedIds,
                    allowReview ? correctOptionIds : null,
                    allowReview ? answer.getIsCorrect() : null,
                    options
            ));
        }
        
        return new QuizAttemptDto.SubmitRes(attemptId, attempt.getScore(), attempt.getCorrectCount(), attempt.getTotalQuestions(), details,
                Boolean.TRUE.equals(attempt.getQuiz().getIsDeleted()), attempt.getAiRiskLevel(), attempt.getAiRiskExplanation(), false);
    }


    @Transactional(readOnly = true)
    public List<QuizAttemptDto.HistoryRes> getAttemptHistory(String studentEmail, Long quizId) {
        Quiz quiz = quizRepository.findById(quizId)
                .orElseThrow(() -> new ResourceNotFoundException("Quiz", quizId));
        
        return quizAttemptRepository.findByUser_EmailAndQuiz_IdOrderByScoreDesc(studentEmail, quiz.getId()).stream()
                .map(a -> new QuizAttemptDto.HistoryRes(a.getId(), a.getScore(), a.getCorrectCount(), a.getTotalQuestions(), a.getSubmittedAt(), a.getQuiz().getId(), a.getStatus(), Boolean.TRUE.equals(a.getQuiz().getIsDeleted()), Boolean.TRUE.equals(a.getQuiz().getAllowReview()),
                        a.getOriginalScore(), a.getReviewStatus(), a.getReviewNote()))
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public QuizAttemptDto.ExplainRes explainWrongAnswer(String studentEmail, QuizAttemptDto.ExplainReq req) {
        User user = userRepository.findByEmail(studentEmail)
                .orElseThrow(() -> new ResourceNotFoundException("User", studentEmail));
        accountRestrictionService.requireAiAllowed(user);

        QuizQuestion question = quizQuestionRepository.findById(req.questionId())
                .orElseThrow(() -> new ResourceNotFoundException("QuizQuestion", req.questionId()));
                
        if (Boolean.FALSE.equals(question.getQuiz().getAllowReview())) {
            throw new AccessDeniedDomainException("Bai thi nay khong cho phep xem lai dap an");
        }
                
        // Chỉ người đã ghi danh khóa chứa bài quiz mới được nhờ AI giải thích (trước đây ai có tài khoản cũng gọi được
        // với questionId bất kỳ: đọc đáp án đúng của đề không thuộc khóa mình và đốt chi phí AI).
        var explainGeneration = question.getQuiz().getMaterialGeneration();
        var explainCourse = explainGeneration.getCourse();
        boolean allowed;
        if (explainCourse == null) {
            // Học liệu cá nhân không gắn khóa: chỉ chủ của học liệu.
            allowed = explainGeneration.getUser() != null && studentEmail.equals(explainGeneration.getUser().getEmail());
        } else {
            boolean isCourseOwner = explainCourse.getInstructor() != null
                    && studentEmail.equals(explainCourse.getInstructor().getEmail());
            allowed = isCourseOwner || enrollmentRepository.existsByUser_IdAndCourse_Id(user.getId(), explainCourse.getId());
        }
        if (!allowed) {
            throw new AccessDeniedDomainException("Bạn cần ghi danh khóa học này để xem giải thích đáp án.");
        }
        
        List<QuizOption> options = quizOptionRepository.findByQuizQuestion_Id(question.getId());
        QuizOption correctOption = options.stream().filter(o -> Boolean.TRUE.equals(o.getIsCorrect())).findFirst().orElse(null);
        QuizOption selectedOption = options.stream().filter(o -> o.getId().equals(req.selectedOptionId())).findFirst().orElse(null);
        
        if (correctOption == null) throw new IllegalArgumentException("Khong tim thay dap an dung");
        
        // Lấy ngôn ngữ từ MaterialGeneration để AI trả lời đúng ngôn ngữ của bộ Quiz (Task 2)
        String quizLanguage = question.getQuiz().getMaterialGeneration().getLanguage();
        String languageInstruction = (quizLanguage != null && !quizLanguage.isBlank())
                ? "CRITICAL RULE: YOU MUST WRITE YOUR ENTIRE RESPONSE IN THE LANGUAGE CORRESPONDING TO CODE '" + quizLanguage + "'. (e.g. if 'ja', you MUST reply entirely in Japanese). DO NOT USE VIETNAMESE OR ENGLISH. THIS IS STRICTLY REQUIRED.\n\n"
                : "";

        String prompt = languageInstruction + "Explain why the answer I chose is wrong and why the correct answer is right.\n" +
                "Question: " + question.getContent() + "\n" +
                "Options:\n" +
                options.stream().map(o -> "- " + o.getContent()).collect(Collectors.joining("\n")) + "\n" +
                "Correct answer: " + correctOption.getContent() + "\n" +
                "My answer: " + (selectedOption != null ? selectedOption.getContent() : "None selected") + "\n" +
                "Please provide a concise, clear, and educational explanation.";
                
        Map<String, Object> payload = Map.of(
                "question", prompt,
                "lesson_id", -1, // Not bound to a specific lesson, just a general explanation
                "history", List.of(),
                "attachments", List.of(),
                "language", quizLanguage != null ? quizLanguage : ""
        );
        
        try {
            // Re-use tutor/ask endpoint which handles generating AI response
            Map res = restTemplate.postForObject(
                    aiWorkerConfig.getBaseUrl() + "/api/v1/tutor/ask", payload, Map.class);
            if (res != null && res.get("answer") != null) {
                return new QuizAttemptDto.ExplainRes((String) res.get("answer"));
            }
        } catch (Exception e) {
            // ignore and fallback
        }
        return new QuizAttemptDto.ExplainRes("Gia sư AI hiện không khả dụng để giải thích câu hỏi này. Vui lòng thử lại sau.");
    }
}
