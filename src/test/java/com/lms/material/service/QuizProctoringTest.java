package com.lms.material.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lms.auth.entity.User;
import com.lms.common.exception.AccessDeniedDomainException;
import com.lms.common.exception.InvalidRequestException;
import com.lms.material.dto.QuizAttemptDto;
import com.lms.material.entity.Quiz;
import com.lms.material.entity.QuizAttempt;
import com.lms.material.entity.QuizAttemptViolation;
import com.lms.material.repository.QuizAttemptRepository;
import com.lms.material.repository.QuizAttemptViolationRepository;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Giám sát thi phía BE: whitelist loại vi phạm và lời gọi Gemini nằm NGOÀI giao dịch, fail-open khi AI-worker không phản hồi. */
@ExtendWith(MockitoExtension.class)
class QuizProctoringTest {

    @Mock private com.lms.material.repository.QuizRepository quizRepository;
    @Mock private com.lms.material.repository.QuizQuestionRepository quizQuestionRepository;
    @Mock private com.lms.material.repository.QuizOptionRepository quizOptionRepository;
    @Mock private QuizAttemptRepository quizAttemptRepository;
    @Mock private com.lms.material.repository.QuizAnswerRepository quizAnswerRepository;
    @Mock private com.lms.auth.repository.UserRepository userRepository;
    @Mock private com.lms.auth.security.AccountRestrictionService accountRestrictionService;
    @Mock private com.lms.catalog.repository.CourseRepository courseRepository;
    @Mock private com.lms.enrollment.repository.EnrollmentRepository enrollmentRepository;
    @Mock private org.springframework.web.client.RestTemplate restTemplate;
    @Mock private com.lms.common.config.AiWorkerConfig aiWorkerConfig;
    @Mock private com.lms.enrollment.service.LessonProgressService lessonProgressService;
    @Mock private QuizAttemptViolationRepository quizAttemptViolationRepository;
    @Mock private com.lms.material.repository.ProctoringRecordingRepository proctoringRecordingRepository;
    @Mock private com.lms.common.storage.StorageService storageService;
    @Mock private org.springframework.context.ApplicationEventPublisher eventPublisher;
    @Mock private com.lms.auth.service.XpService xpService;
    @Mock private ProctoringFrameClient proctoringFrameClient;
    @Spy private ProctoringSettings proctoringSettings = new ProctoringSettings();
    @Spy private TransactionTemplate transactionTemplate = new TransactionTemplate(org.mockito.Mockito.mock(PlatformTransactionManager.class));
    @InjectMocks private QuizService service;

    private QuizAttempt attempt;

    @BeforeEach
    void setUp() {
        User u = new User();
        u.setEmail("hs@example.com");
        Quiz quiz = new Quiz();
        quiz.setIsProctored(true);
        quiz.setMaxViolations(3);
        attempt = new QuizAttempt();
        attempt.setUser(u);
        attempt.setQuiz(quiz);
        attempt.setStatus("IN_PROGRESS");
        attempt.setViolationCount(0);
        proctoringSettings.setFrameAnalysisEnabled(true); // các test phân tích khung hình bên dưới cần đường này mở
    }

    private QuizAttemptDto.ViolationReq violation(String type) {
        return new QuizAttemptDto.ViolationReq(type, "chi tiết", 12);
    }

    private QuizAttemptDto.ProctorFrameReq frame() {
        return new QuizAttemptDto.ProctorFrameReq("AAAA", "image/jpeg", 30);
    }

    // ---------- whitelist loại vi phạm ----------

    @Test
    void loaiViPhamLa_biTuChoi_vaKhongGhiGi() {
        assertThatThrownBy(() -> service.recordViolation("hs@example.com", 1L, violation("KHONG_CO_LOAI_NAY")))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.recordViolation("hs@example.com", 1L, violation(null)))
                .isInstanceOf(InvalidRequestException.class);
        verify(quizAttemptViolationRepository, never()).save(any());
    }

    @Test
    void moiLoaiDangDuocFeVaMobileGui_vanGhiDuoc() {
        List<String> cu = List.of("TAB_SWITCH", "WINDOW_BLUR", "FULLSCREEN_EXIT", "NO_FACE", "MULTIPLE_FACES",
                "HEAD_TURNED", "GAZE_AWAY", "AUDIO_VOICE_DETECTED", "DEVTOOLS_OPEN", "COPY_PASTE_BLOCKED",
                "SCREENSHOT", "IDLE_TOO_LONG");
        List<String> moi = List.of("EYE_GAZE_AWAY", "TALKING_DETECTED", "LIP_MOVEMENT", "PHONE_DETECTED",
                "BOOK_DETECTED", "SOUND_DETECTED", "IDENTITY_MISMATCH", "SPOOF_DETECTED");
        when(quizAttemptRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(attempt));

        for (String type : cu) {
            service.recordViolation("hs@example.com", 1L, violation(type));
        }
        for (String type : moi) {
            service.recordViolation("hs@example.com", 1L, violation(type));
        }

        ArgumentCaptor<QuizAttemptViolation> saved = ArgumentCaptor.forClass(QuizAttemptViolation.class);
        verify(quizAttemptViolationRepository, org.mockito.Mockito.times(cu.size() + moi.size())).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(QuizAttemptViolation::getType).containsAll(cu).containsAll(moi);
    }

    @Test
    void loaiChiGhiNhan_luuLai_nhungKhongCongSoDemVaKhongTuNop() {
        attempt.setViolationCount(2); // max = 3: nếu bị cộng thì chạm ngưỡng tự nộp
        when(quizAttemptRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(attempt));

        QuizAttemptDto.ViolationRes res = service.recordViolation("hs@example.com", 1L, violation("LIP_MOVEMENT"));

        verify(quizAttemptViolationRepository).save(any(QuizAttemptViolation.class));
        assertThat(res.violationCount()).isEqualTo(2);
        assertThat(res.shouldAutoSubmit()).isFalse();
        assertThat(attempt.getViolationCount()).isEqualTo(2);
        verify(quizAttemptRepository, never()).save(any());
    }

    @Test
    void amThanhBatThuong_macDinhChiGhiNhan_khongCongSoDem() {
        attempt.setViolationCount(2);
        when(quizAttemptRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(attempt));

        QuizAttemptDto.ViolationRes res = service.recordViolation("hs@example.com", 1L, violation("SOUND_DETECTED"));

        verify(quizAttemptViolationRepository).save(any(QuizAttemptViolation.class));
        assertThat(res.violationCount()).isEqualTo(2);
        assertThat(res.shouldAutoSubmit()).isFalse();
    }

    @Test
    void datDanhSachGhiNhanRong_moiLoaiDeuTinhVaoSoDem() {
        proctoringSettings.setViolationTypesAdvisory("");
        attempt.setViolationCount(2);
        when(quizAttemptRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(attempt));

        QuizAttemptDto.ViolationRes res = service.recordViolation("hs@example.com", 1L, violation("LIP_MOVEMENT"));

        assertThat(res.violationCount()).isEqualTo(3);
        assertThat(res.shouldAutoSubmit()).isTrue();
    }

    @Test
    void loaiCu_vanTinhVaoSoDemNhuTruoc() {
        when(quizAttemptRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(attempt));

        QuizAttemptDto.ViolationRes res = service.recordViolation("hs@example.com", 1L, violation("TAB_SWITCH"));

        assertThat(res.violationCount()).isEqualTo(1);
    }

    @Test
    void tatCoEnforce_nhanMoiChuoiNhuTruocDay() {
        proctoringSettings.setViolationTypesEnforce(false);
        when(quizAttemptRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(attempt));

        service.recordViolation("hs@example.com", 1L, violation("LOAI_TU_DAT"));

        verify(quizAttemptViolationRepository).save(any(QuizAttemptViolation.class));
    }

    // ---------- analyzeProctorFrame ----------

    @Test
    void khungHinhBatThuong_ghiViPham_vaGoiAiWorkerGiuaHaiGiaoDichNganRieng() {
        when(quizAttemptRepository.findById(5L)).thenReturn(Optional.of(attempt));
        when(quizAttemptRepository.findByIdForUpdate(5L)).thenReturn(Optional.of(attempt));
        Map<String, Object> ai = new HashMap<>();
        ai.put("person_count", 2);
        ai.put("gaze_direction", "screen");
        ai.put("reasoning", "Có hai người trong khung hình");
        when(proctoringFrameClient.analyze(any())).thenReturn(ai);

        QuizAttemptDto.ProctorFrameRes res = service.analyzeProctorFrame("hs@example.com", 5L, frame());

        assertThat(res.flagged()).isTrue();
        // MULTIPLE_FACES mặc định chỉ là gợi ý (13/12/2026): có ghi cho giảng viên nhưng không cộng số vi phạm.
        assertThat(res.violationCount()).isZero();
        ArgumentCaptor<QuizAttemptViolation> saved = ArgumentCaptor.forClass(QuizAttemptViolation.class);
        verify(quizAttemptViolationRepository).save(saved.capture());
        assertThat(saved.getValue().getType()).isEqualTo("MULTIPLE_FACES");

        // Thứ tự: (1) giao dịch đọc quyền → (2) gọi AI-worker → (3) giao dịch ghi. Gọi AI ở giữa = ngoài mọi giao dịch.
        InOrder order = inOrder(transactionTemplate, proctoringFrameClient);
        order.verify(transactionTemplate).execute(any());
        order.verify(proctoringFrameClient).analyze(any());
        order.verify(transactionTemplate).execute(any());
    }

    @Test
    void khongCoMatVaNhieuMat_macDinhChiLaGoiY_khongCongSoDemVaKhongTuNop() {
        attempt.setViolationCount(2); // max = 3: nếu bị cộng thì chạm ngưỡng tự nộp
        when(quizAttemptRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(attempt));

        for (String type : List.of("NO_FACE", "MULTIPLE_FACES", "GAZE_AWAY")) {
            QuizAttemptDto.ViolationRes res = service.recordViolation("hs@example.com", 1L, violation(type));
            assertThat(res.violationCount()).as(type).isEqualTo(2);
            assertThat(res.shouldAutoSubmit()).as(type).isFalse();
        }
        verify(quizAttemptViolationRepository, org.mockito.Mockito.times(3)).save(any(QuizAttemptViolation.class));
    }

    @Test
    void phanTichKhungHinhMacDinhTat_khongGoiAiWorker_khongTinhViPham() {
        proctoringSettings.setFrameAnalysisEnabled(false);
        attempt.setViolationCount(1);
        when(quizAttemptRepository.findById(5L)).thenReturn(Optional.of(attempt));

        QuizAttemptDto.ProctorFrameRes res = service.analyzeProctorFrame("hs@example.com", 5L, frame());

        assertThat(res.flagged()).isFalse();
        assertThat(res.personCount()).isNull();
        assertThat(res.violationCount()).isEqualTo(1);
        assertThat(res.shouldAutoSubmit()).isFalse();
        verify(proctoringFrameClient, never()).analyze(any());
        verify(quizAttemptViolationRepository, never()).save(any());
    }

    @Test
    void khungHinhBinhThuong_khongGhiViPham() {
        when(quizAttemptRepository.findById(5L)).thenReturn(Optional.of(attempt));
        Map<String, Object> ai = new HashMap<>();
        ai.put("person_count", 1);
        ai.put("gaze_direction", "screen");
        when(proctoringFrameClient.analyze(any())).thenReturn(ai);

        QuizAttemptDto.ProctorFrameRes res = service.analyzeProctorFrame("hs@example.com", 5L, frame());

        assertThat(res.flagged()).isFalse();
        assertThat(res.personCount()).isEqualTo(1);
        verify(quizAttemptViolationRepository, never()).save(any());
    }

    @Test
    void aiWorkerKhongPhanHoi_failOpen_khongTinhLaViPham() {
        attempt.setViolationCount(2);
        when(quizAttemptRepository.findById(5L)).thenReturn(Optional.of(attempt));
        when(proctoringFrameClient.analyze(any())).thenReturn(null);

        QuizAttemptDto.ProctorFrameRes res = service.analyzeProctorFrame("hs@example.com", 5L, frame());

        assertThat(res.flagged()).isFalse();
        assertThat(res.personCount()).isNull();
        assertThat(res.gazeDirection()).isNull();
        assertThat(res.violationCount()).isEqualTo(2);
        assertThat(res.maxViolations()).isEqualTo(3);
        assertThat(res.shouldAutoSubmit()).isFalse();
        verify(quizAttemptViolationRepository, never()).save(any());
    }

    @Test
    void khongPhaiChuBaiThi_biTuChoi_vaKhongGoiAiWorker() {
        when(quizAttemptRepository.findById(5L)).thenReturn(Optional.of(attempt));

        assertThatThrownBy(() -> service.analyzeProctorFrame("nguoi.la@example.com", 5L, frame()))
                .isInstanceOf(AccessDeniedDomainException.class);
        verify(proctoringFrameClient, never()).analyze(any());
    }

    @Test
    void baiThiKhongBatGiamSat_biTuChoi_vaKhongGoiAiWorker() {
        attempt.getQuiz().setIsProctored(false);
        when(quizAttemptRepository.findById(5L)).thenReturn(Optional.of(attempt));

        assertThatThrownBy(() -> service.analyzeProctorFrame("hs@example.com", 5L, frame()))
                .isInstanceOf(AccessDeniedDomainException.class);
        verify(proctoringFrameClient, never()).analyze(any());
    }

    // ---------- giám sát v2: chống ghi dồn, cắt detail, GAZE_UNKNOWN, hạn mức khung hình ----------

    @Test
    void cungLoaiViPhamTrongCuaSoChongGhiDon_chiGhiMotLan() {
        when(quizAttemptRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(attempt));
        QuizAttemptViolation truoc = new QuizAttemptViolation();
        truoc.setType("TAB_SWITCH");
        org.springframework.test.util.ReflectionTestUtils.setField(truoc, "createdAt", java.time.LocalDateTime.now().minusSeconds(3));
        when(quizAttemptViolationRepository.findFirstByAttempt_IdAndTypeOrderByCreatedAtDesc(1L, "TAB_SWITCH"))
                .thenReturn(Optional.of(truoc));

        QuizAttemptDto.ViolationRes res = service.recordViolation("hs@example.com", 1L, violation("TAB_SWITCH"));

        assertThat(res.violationCount()).isZero();
        verify(quizAttemptViolationRepository, never()).save(any());
    }

    @Test
    void viPhamCuDaQuaCuaSoChongGhiDon_vanDuocGhi() {
        when(quizAttemptRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(attempt));
        QuizAttemptViolation truoc = new QuizAttemptViolation();
        truoc.setType("TAB_SWITCH");
        org.springframework.test.util.ReflectionTestUtils.setField(truoc, "createdAt", java.time.LocalDateTime.now().minusSeconds(60));
        when(quizAttemptViolationRepository.findFirstByAttempt_IdAndTypeOrderByCreatedAtDesc(1L, "TAB_SWITCH"))
                .thenReturn(Optional.of(truoc));

        QuizAttemptDto.ViolationRes res = service.recordViolation("hs@example.com", 1L, violation("TAB_SWITCH"));

        assertThat(res.violationCount()).isEqualTo(1);
        verify(quizAttemptViolationRepository).save(any());
    }

    @Test
    void detailDoTrinhDuyetGui_biCatNgan_vaDanNhanNguonClient() {
        when(quizAttemptRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(attempt));
        String dai = "x".repeat(5000);

        service.recordViolation("hs@example.com", 1L, new QuizAttemptDto.ViolationReq("TAB_SWITCH", dai, 5));

        ArgumentCaptor<QuizAttemptViolation> saved = ArgumentCaptor.forClass(QuizAttemptViolation.class);
        verify(quizAttemptViolationRepository).save(saved.capture());
        assertThat(saved.getValue().getDetail()).hasSize(QuizService.MAX_VIOLATION_DETAIL);
        assertThat(saved.getValue().getSource()).isEqualTo("CLIENT");
    }

    @Test
    void huongNhinUnknown_chiLaGoiY_khongCongSoDemVaGhiNhanNguonFrame() {
        when(quizAttemptRepository.findById(5L)).thenReturn(Optional.of(attempt));
        when(quizAttemptRepository.findByIdForUpdate(5L)).thenReturn(Optional.of(attempt));
        Map<String, Object> ai = new HashMap<>();
        ai.put("person_count", 1);
        ai.put("gaze_direction", "unknown");
        when(proctoringFrameClient.analyze(any())).thenReturn(ai);

        QuizAttemptDto.ProctorFrameRes res = service.analyzeProctorFrame("hs@example.com", 5L, frame());

        assertThat(res.violationCount()).isZero();
        ArgumentCaptor<QuizAttemptViolation> saved = ArgumentCaptor.forClass(QuizAttemptViolation.class);
        verify(quizAttemptViolationRepository).save(saved.capture());
        assertThat(saved.getValue().getType()).isEqualTo("GAZE_UNKNOWN");
        assertThat(saved.getValue().getSource()).isEqualTo("FRAME");
    }

    @Test
    void guiKhungHinhDonDap_khungThuHaiBiBoQua_khongGoiAiLanHai() {
        when(quizAttemptRepository.findById(5L)).thenReturn(Optional.of(attempt));
        Map<String, Object> ai = new HashMap<>();
        ai.put("person_count", 1);
        ai.put("gaze_direction", "screen");
        when(proctoringFrameClient.analyze(any())).thenReturn(ai);

        service.analyzeProctorFrame("hs@example.com", 5L, frame());
        QuizAttemptDto.ProctorFrameRes second = service.analyzeProctorFrame("hs@example.com", 5L, frame());

        assertThat(second.flagged()).isFalse();
        assertThat(second.personCount()).isNull();
        verify(proctoringFrameClient, org.mockito.Mockito.times(1)).analyze(any());
    }

    @Test
    void vuotHanMucKhungHinhMoiLuotThi_biBoQua() {
        proctoringSettings.setFrameMaxPerAttempt(0);
        when(quizAttemptRepository.findById(5L)).thenReturn(Optional.of(attempt));

        QuizAttemptDto.ProctorFrameRes res = service.analyzeProctorFrame("hs@example.com", 5L, frame());

        assertThat(res.flagged()).isFalse();
        verify(proctoringFrameClient, never()).analyze(any());
    }

    // ---------- giải thích đáp án: phải ghi danh khóa ----------

    @Test
    void giaiThichDapAn_khongGhiDanh_biTuChoi_vaKhongGoiAi() {
        User hs = attempt.getUser();
        ReflectionTestUtilsHolder.setId(hs, 9L);
        com.lms.catalog.entity.Course course = new com.lms.catalog.entity.Course();
        ReflectionTestUtilsHolder.setId(course, 4L);
        User gv = new User();
        gv.setEmail("gv@example.com");
        course.setInstructor(gv);
        com.lms.material.entity.MaterialGeneration mg = new com.lms.material.entity.MaterialGeneration();
        mg.setCourse(course);
        attempt.getQuiz().setMaterialGeneration(mg);
        com.lms.material.entity.QuizQuestion q = new com.lms.material.entity.QuizQuestion();
        q.setQuiz(attempt.getQuiz());
        when(userRepository.findByEmail("hs@example.com")).thenReturn(Optional.of(hs));
        when(quizQuestionRepository.findById(7L)).thenReturn(Optional.of(q));
        when(enrollmentRepository.existsByUser_IdAndCourse_Id(9L, 4L)).thenReturn(false);

        assertThatThrownBy(() -> service.explainWrongAnswer("hs@example.com", new QuizAttemptDto.ExplainReq(7L, 1L)))
                .isInstanceOf(AccessDeniedDomainException.class);
        verify(restTemplate, never()).postForObject(org.mockito.ArgumentMatchers.anyString(), any(), org.mockito.ArgumentMatchers.eq(Map.class));
    }

    private static final class ReflectionTestUtilsHolder {
        static void setId(Object target, Long id) {
            org.springframework.test.util.ReflectionTestUtils.setField(target, "id", id);
        }
    }
}
