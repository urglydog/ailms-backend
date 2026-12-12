package com.lms.material.service;

import com.lms.catalog.entity.Lesson;
import com.lms.catalog.repository.LessonRepository;
import com.lms.common.enums.GenStatus;
import com.lms.common.enums.MaterialType;
import com.lms.common.enums.ScopeType;
import com.lms.common.exception.ResourceNotFoundException;
import com.lms.dubbing.dto.InternalDubbingDto.SegmentDto;
import com.lms.dubbing.entity.Transcript;
import com.lms.dubbing.entity.TranscriptSegment;
import com.lms.dubbing.repository.TranscriptRepository;
import com.lms.dubbing.repository.TranscriptSegmentRepository;
import com.lms.dubbing.service.TranscriptPersistenceService;
import com.lms.material.dto.InternalMaterialDto.FinishReq;
import com.lms.material.dto.InternalMaterialDto.GenerationContextRes;
import com.lms.material.dto.InternalMaterialDto.LessonContextDto;
import com.lms.material.dto.InternalMaterialDto.FlashcardDto;
import com.lms.material.dto.InternalMaterialDto.QuizDto;
import com.lms.material.entity.Flashcard;
import com.lms.material.entity.FlashcardDeck;
import com.lms.material.entity.MaterialGeneration;
import com.lms.material.entity.Mindmap;
import com.lms.material.entity.Quiz;
import com.lms.material.entity.QuizOption;
import com.lms.material.entity.QuizQuestion;
import com.lms.material.repository.FlashcardDeckRepository;
import com.lms.material.repository.FlashcardRepository;
import com.lms.material.repository.MaterialGenerationRepository;
import com.lms.material.repository.MindmapRepository;
import com.lms.material.repository.QuizOptionRepository;
import com.lms.material.repository.QuizQuestionRepository;
import com.lms.material.repository.QuizRepository;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class InternalMaterialService {

    private final MaterialGenerationRepository materialGenerationRepository;
    private final TranscriptRepository transcriptRepository;
    private final TranscriptSegmentRepository transcriptSegmentRepository;
    private final LessonRepository lessonRepository;
    private final TranscriptPersistenceService transcriptPersistenceService;
    private final MindmapRepository mindmapRepository;
    private final FlashcardDeckRepository flashcardDeckRepository;
    private final FlashcardRepository flashcardRepository;
    private final QuizRepository quizRepository;
    private final QuizQuestionRepository quizQuestionRepository;
    private final QuizOptionRepository quizOptionRepository;
    private final com.lms.common.repository.AiUsageLogRepository aiUsageLogRepository;
    private final com.lms.common.service.AiPricing aiPricing;

    @Transactional(readOnly = true)
    public GenerationContextRes getContext(Long generationId) {
        MaterialGeneration generation = materialGenerationRepository.findById(generationId)
                .orElseThrow(() -> new ResourceNotFoundException("MaterialGeneration", generationId));

        List<TranscriptSegment> sourceSegments;
        if (generation.getScopeType() == ScopeType.WHOLE_COURSE) {
            sourceSegments = transcriptSegmentRepository.findByCourseIdAndIsSourceTrue(generation.getCourse().getId());
        } else if (generation.getScopeType() == ScopeType.CHAPTER) {
            sourceSegments = transcriptSegmentRepository.findByChapterIdAndIsSourceTrue(generation.getScopeRefId());
        } else if (generation.getScopeType() == ScopeType.CUSTOM_LESSONS && generation.getCustomLessonIds() != null && !generation.getCustomLessonIds().trim().isEmpty()) {
            List<Long> lessonIds = java.util.Arrays.stream(generation.getCustomLessonIds().replaceAll("[\\[\\]\"]", "").split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .map(Long::parseLong)
                    .toList();
            sourceSegments = transcriptSegmentRepository.findByLessonIdInAndIsSourceTrue(lessonIds);
        } else {
            sourceSegments = List.of(); // Should not happen based on BR-MAT-01
        }

        // Nhóm theo bài học — mỗi bài có thể ĐÃ có bản dịch sẵn cho đúng ngôn ngữ đích của yêu cầu
        // này (do lồng tiếng hoặc lần sinh học liệu trước) hay chưa; AI Worker chỉ cần tự dịch
        // (rồi báo lại để lưu) cho những bài CHƯA có, xem docblock {@code LessonContextDto}.
        Map<Long, List<TranscriptSegment>> byLesson = new LinkedHashMap<>();
        for (TranscriptSegment segment : sourceSegments) {
            Long lessonId = segment.getTranscript().getLesson().getId();
            byLesson.computeIfAbsent(lessonId, k -> new java.util.ArrayList<>()).add(segment);
        }

        List<LessonContextDto> lessonDtos = byLesson.entrySet().stream()
                .map(entry -> toLessonContextDto(entry.getKey(), entry.getValue(), generation.getLanguage()))
                .toList();

        return GenerationContextRes.builder()
                .generationId(generation.getId())
                .courseId(generation.getCourse().getId())
                .courseTitle(generation.getCourse().getTitle())
                .materialType(generation.getMaterialType().name())
                .language(generation.getLanguage())
                .scopeType(generation.getScopeType().name())
                .scopeRefId(generation.getScopeRefId())
                .quantityLevel(generation.getQuantityLevel() != null ? generation.getQuantityLevel().name() : null)
                .difficultyLevel(generation.getDifficultyLevel() != null ? generation.getDifficultyLevel().name() : null)
                .courseLessonCount(transcriptRepository.countLessonsWithSourceTranscriptByCourseId(generation.getCourse().getId()))
                .lessons(lessonDtos)
                .build();
    }

    private LessonContextDto toLessonContextDto(Long lessonId, List<TranscriptSegment> sourceSegs, String targetLanguage) {
        Lesson lesson = sourceSegs.get(0).getTranscript().getLesson();
        java.util.Optional<Transcript> targetTranscript = transcriptRepository.findByLesson_IdAndLanguage(lessonId, targetLanguage);

        if (targetTranscript.isPresent()) {
            List<SegmentDto> targetDtos = transcriptSegmentRepository.findByTranscript_IdOrderBySeqAsc(targetTranscript.get().getId())
                    .stream().map(this::toSegmentDto).toList();
            return LessonContextDto.builder()
                    .lessonId(lessonId)
                    .sourceLanguage(lesson.getSourceLanguage())
                    .targetTranscriptAvailable(true)
                    .sourceSegments(List.of())
                    .targetSegments(targetDtos)
                    .build();
        }

        List<SegmentDto> sourceDtos = sourceSegs.stream()
                .sorted(java.util.Comparator.comparing(TranscriptSegment::getSeq))
                .map(this::toSegmentDto)
                .toList();
        return LessonContextDto.builder()
                .lessonId(lessonId)
                .sourceLanguage(lesson.getSourceLanguage())
                .targetTranscriptAvailable(false)
                .sourceSegments(sourceDtos)
                .targetSegments(List.of())
                .build();
    }

    private SegmentDto toSegmentDto(TranscriptSegment segment) {
        return new SegmentDto(segment.getSeq(), segment.getStartSec(), segment.getEndSec(), segment.getText(),
                segment.getSpeechRate(), segment.getWasSummarized(), segment.getQualityFlags(), segment.getOriginalText());
    }

    /** UC24/25 — AI Worker tự dịch (khi {@code targetTranscriptAvailable=false}) rồi báo lại đây
     * để lưu, tái sử dụng được cho lần lồng tiếng sau này (xem {@code InternalDubbingService}). */
    @Transactional
    public void saveTranslatedSegments(Long lessonId, String language, List<SegmentDto> segments) {
        if (segments == null || segments.isEmpty()) {
            return;
        }
        Lesson lesson = lessonRepository.findById(lessonId)
                .orElseThrow(() -> new ResourceNotFoundException("Lesson", lessonId));
        transcriptPersistenceService.saveTargetSegments(lesson, language, segments);
    }

    @Transactional
    public void finish(Long generationId, FinishReq req) {
        MaterialGeneration generation = materialGenerationRepository.findById(generationId)
                .orElseThrow(() -> new ResourceNotFoundException("MaterialGeneration", generationId));

        // Lớp kiểm cuối ở BE (ai-worker đã lọc ở material_validation): chỉ nhận câu có nội dung, có ít nhất 2 lựa chọn và
        // đáp án đúng KHỚP CHÍNH XÁC một lựa chọn. Trước đây câu không khớp vẫn được lưu thành câu "không có đáp án đúng"
        // — học viên không thể trả lời đúng câu đó.
        List<QuizDto> validQuizzes = req.quizzes() == null ? List.of() : req.quizzes().stream()
                .filter(d -> d != null && d.content() != null && !d.content().isBlank()
                        && d.options() != null && d.options().size() >= 2
                        && d.correct_answer() != null && d.options().contains(d.correct_answer()))
                .toList();

        if ("COMPLETED".equals(req.outcome())) {
            generation.setStatus(GenStatus.COMPLETED);

            if (generation.getMaterialType() == MaterialType.MINDMAP) {
                Mindmap mindmap = new Mindmap();
                mindmap.setMaterialGeneration(generation);
                mindmap.setMermaidCode(req.mermaidCode());

                // Count basic nodes (just an approximation by counting newlines)
                int nodes = req.mermaidCode() != null ? req.mermaidCode().split("\n").length : 0;
                mindmap.setNodeCount(nodes);

                mindmapRepository.save(mindmap);
            } else if (generation.getMaterialType() == MaterialType.FLASHCARD && req.flashcards() != null) {
                FlashcardDeck deck = new FlashcardDeck();
                deck.setMaterialGeneration(generation);
                deck.setCardCount(req.flashcards().size());
                deck = flashcardDeckRepository.save(deck);

                for (FlashcardDto dto : req.flashcards()) {
                    Flashcard fc = new Flashcard();
                    fc.setFlashcardDeck(deck);
                    fc.setFrontText(dto.front_text());
                    fc.setBackText(dto.back_text());
                    flashcardRepository.save(fc);
                }
            } else if (generation.getMaterialType() == MaterialType.QUIZ && req.quizzes() != null && validQuizzes.isEmpty()) {
                generation.setStatus(GenStatus.FAILED);
                generation.setErrorMessage("Hệ thống chưa tạo được bộ câu hỏi đạt yêu cầu từ nội dung này. Bạn vui lòng thử tạo lại sau ít phút.");
            } else if (generation.getMaterialType() == MaterialType.QUIZ && req.quizzes() != null) {
                Quiz quiz = new Quiz();
                quiz.setMaterialGeneration(generation);
                quiz.setQuestionCount(validQuizzes.size());
                // BUG THẬT (12/10/2026, user báo cáo) — trước đây CHỈ scope CUSTOM_LESSONS mới
                // được gán LECTURE_QUIZ, còn lại (KHÓA HỌC/CHƯƠNG — trường hợp phổ biến nhất) mặc
                // định OFFICIAL_EXAM, khiến quiz TỰ SINH của chính học viên hiện nhầm nhãn "Bài thi
                // chính thức · có tính giờ" và bấm vào bị BE từ chối ("Bai thi nay khong phai la
                // bai thi chinh thuc", QuizService.startAttempt kiểm tra `isOfficial`, field này
                // luôn `false` ở đây vì flow này KHÔNG liên quan `InstructorMaterialController`).
                // Toàn bộ nhánh `finish()` này chỉ phục vụ sinh học liệu CÁ NHÂN (tự học/ôn tập)
                // — không có `scopeType` nào ở đây là "thi chính thức" cả, nên luôn là LECTURE_QUIZ
                // bất kể scope.
                // NGOẠI LỆ (21/11/2026): giảng viên của khóa chọn "Thi chính thức" ở form tạo bằng AI thì `generation.quizType` = OFFICIAL_EXAM
                // (MaterialGenerationService.create chỉ nhận giá trị này từ giảng viên của khóa); trước đây lựa chọn bị bỏ rơi nên đề thi có giám sát mở như Quick Check.
                quiz.setQuizType(generation.getQuizType() == com.lms.common.enums.QuizType.OFFICIAL_EXAM
                        ? com.lms.common.enums.QuizType.OFFICIAL_EXAM
                        : com.lms.common.enums.QuizType.LECTURE_QUIZ);
                quiz = quizRepository.save(quiz);

                int order = 1;
                for (QuizDto dto : validQuizzes) {
                    QuizQuestion q = new QuizQuestion();
                    q.setQuiz(quiz);
                    q.setContent(dto.content());
                    q.setDisplayOrder(order++);
                    q = quizQuestionRepository.save(q);

                    if (dto.options() != null) {
                        for (String optText : dto.options()) {
                            QuizOption opt = new QuizOption();
                            opt.setQuizQuestion(q);
                            opt.setContent(optText);
                            opt.setIsCorrect(optText.equals(dto.correct_answer()));
                            quizOptionRepository.save(opt);
                        }
                    }
                }
            }
        } else {
            generation.setStatus(GenStatus.FAILED);
            generation.setErrorMessage(req.errorMessage());
        }

        if (req.usageMetadata() != null) {
            com.lms.common.entity.AiUsageLog usageLog = new com.lms.common.entity.AiUsageLog();
            usageLog.setUserId(generation.getUser().getId());
            usageLog.setFeatureType(generation.getMaterialType().name());

            int promptTokens = req.usageMetadata().promptTokens() != null ? req.usageMetadata().promptTokens() : 0;
            int completionTokens = req.usageMetadata().completionTokens() != null ? req.usageMetadata().completionTokens() : 0;

            int thinkingTokens = req.usageMetadata().thinkingTokens() != null ? Math.max(0, req.usageMetadata().thinkingTokens()) : 0;
            String model = req.usageMetadata().model();

            usageLog.setPromptTokens(promptTokens);
            usageLog.setCompletionTokens(completionTokens);
            usageLog.setThinkingTokens(thinkingTokens);
            usageLog.setTotalTokens(promptTokens + completionTokens + thinkingTokens);
            usageLog.setModel(model == null || model.isBlank() ? null : model.substring(0, Math.min(80, model.length())));

            // Cùng bảng giá theo model với mọi tính năng AI khác (xem AiPricing); token suy nghĩ tính như token đầu ra.
            usageLog.setCostUsd(aiPricing.textCost(usageLog.getModel(), null, promptTokens, completionTokens, thinkingTokens));

            aiUsageLogRepository.save(usageLog);
        }

        materialGenerationRepository.save(generation);
    }
}
