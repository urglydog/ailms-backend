package com.lms.material.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lms.auth.entity.User;
import com.lms.catalog.entity.Course;
import com.lms.common.exception.AccessDeniedDomainException;
import com.lms.common.exception.InvalidRequestException;
import com.lms.common.service.NotificationService;
import com.lms.enrollment.service.LessonProgressService;
import com.lms.material.entity.MaterialGeneration;
import com.lms.material.entity.ProctoringReviewLog;
import com.lms.material.entity.Quiz;
import com.lms.material.entity.QuizAttempt;
import com.lms.material.entity.QuizAttemptViolation;
import com.lms.material.repository.ProctoringReviewLogRepository;
import com.lms.material.repository.QuizAttemptRepository;
import com.lms.material.repository.QuizAttemptViolationRepository;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/** Giảng viên duyệt kết quả giám sát thi: quyền sở hữu, bắt buộc lý do, hủy kết quả/sửa điểm, báo nhầm tính lại số đếm. */
@ExtendWith(MockitoExtension.class)
class ProctoringReviewServiceTest {

    @Mock private QuizAttemptRepository quizAttemptRepository;
    @Mock private QuizAttemptViolationRepository violationRepository;
    @Mock private ProctoringReviewLogRepository reviewLogRepository;
    @Mock private NotificationService notificationService;
    @Mock private LessonProgressService lessonProgressService;
    @Spy private ProctoringSettings proctoringSettings = new ProctoringSettings();
    @InjectMocks private ProctoringReviewService service;

    private QuizAttempt attempt;

    @BeforeEach
    void setUp() {
        User gv = new User();
        gv.setEmail("gv@example.com");
        ReflectionTestUtils.setField(gv, "id", 7L);
        User hs = new User();
        hs.setEmail("hs@example.com");
        ReflectionTestUtils.setField(hs, "id", 9L);
        Course course = new Course();
        course.setInstructor(gv);
        MaterialGeneration mg = new MaterialGeneration();
        mg.setCourse(course);
        Quiz quiz = new Quiz();
        quiz.setMaterialGeneration(mg);
        quiz.setIsOfficial(true);
        ReflectionTestUtils.setField(quiz, "id", 3L);
        attempt = new QuizAttempt();
        ReflectionTestUtils.setField(attempt, "id", 11L);
        attempt.setQuiz(quiz);
        attempt.setUser(hs);
        attempt.setStatus("COMPLETED");
        attempt.setScore(new BigDecimal("8.50"));
        attempt.setViolationCount(2);
        when(quizAttemptRepository.findByIdForUpdate(11L)).thenReturn(Optional.of(attempt));
    }

    @Test
    void khongPhaiChuKhoa_biTuChoi() {
        assertThatThrownBy(() -> service.review("nguoi.la@example.com", 11L, "FALSE_POSITIVE", null, null))
                .isInstanceOf(AccessDeniedDomainException.class);
        verify(quizAttemptRepository, never()).save(any());
    }

    @Test
    void huyKetQuaKhongCoLyDo_biTuChoi() {
        assertThatThrownBy(() -> service.review("gv@example.com", 11L, "INVALIDATE", "  ", null))
                .isInstanceOf(InvalidRequestException.class);
        assertThat(attempt.getScore()).isEqualByComparingTo("8.50");
    }

    @Test
    void huyKetQua_diemVeKhong_giuDiemGoc_vaBaoHocVien() {
        var res = service.review("gv@example.com", 11L, "INVALIDATE", "Có người thứ hai trong video", null);

        assertThat(res.reviewStatus()).isEqualTo("INVALIDATED");
        assertThat(attempt.getScore()).isEqualByComparingTo("0");
        assertThat(attempt.getOriginalScore()).isEqualByComparingTo("8.50");
        assertThat(attempt.getStatus()).isEqualTo("COMPLETED");
        verify(lessonProgressService).recalculateEnrollmentProgress(any(), any());
        ArgumentCaptor<String> content = ArgumentCaptor.forClass(String.class);
        verify(notificationService).notify(eq(9L), eq("PROCTORING_REVIEW"), anyString(), content.capture(), eq("/exam/3/history"));
        assertThat(content.getValue()).contains("làm lại").contains("Có người thứ hai trong video");
        ArgumentCaptor<ProctoringReviewLog> log = ArgumentCaptor.forClass(ProctoringReviewLog.class);
        verify(reviewLogRepository).save(log.capture());
        assertThat(log.getValue().getAction()).isEqualTo("INVALIDATE");
        assertThat(log.getValue().getReviewerId()).isEqualTo(7L);
    }

    @Test
    void suaDiemNgoaiKhoang_biTuChoi() {
        assertThatThrownBy(() -> service.review("gv@example.com", 11L, "SCORE_OVERRIDE", "Chấm lại thủ công", new BigDecimal("11")))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.review("gv@example.com", 11L, "SCORE_OVERRIDE", "Chấm lại thủ công", null))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void suaDiem_luuDiemGocMotLan_roiKhoiPhucDuoc() {
        service.review("gv@example.com", 11L, "SCORE_OVERRIDE", "Chấm lại thủ công", new BigDecimal("7"));
        assertThat(attempt.getScore()).isEqualByComparingTo("7");
        assertThat(attempt.getOriginalScore()).isEqualByComparingTo("8.50");

        service.review("gv@example.com", 11L, "SCORE_OVERRIDE", "Điều chỉnh thêm", new BigDecimal("6"));
        assertThat(attempt.getOriginalScore()).isEqualByComparingTo("8.50");

        var res = service.review("gv@example.com", 11L, "RESTORE", "Giữ lại điểm máy chấm", null);
        assertThat(attempt.getScore()).isEqualByComparingTo("8.50");
        assertThat(attempt.getOriginalScore()).isNull();
        assertThat(res.reviewStatus()).isEqualTo("FALSE_POSITIVE");
    }

    @Test
    void khoiPhucKhiChuaSuaDiem_biTuChoi() {
        assertThatThrownBy(() -> service.review("gv@example.com", 11L, "RESTORE", "Thử khôi phục", null))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void baoNham_giuDiem_vaBaoHocVienKhongTinhLaiTienDo() {
        var res = service.review("gv@example.com", 11L, "FALSE_POSITIVE", null, null);

        assertThat(res.reviewStatus()).isEqualTo("FALSE_POSITIVE");
        assertThat(attempt.getScore()).isEqualByComparingTo("8.50");
        verify(lessonProgressService, never()).recalculateEnrollmentProgress(any(), any());
        verify(notificationService).notify(eq(9L), eq("PROCTORING_REVIEW"), anyString(), anyString(), anyString());
    }

    @Test
    void thaoTacLa_biTuChoi() {
        assertThatThrownBy(() -> service.review("gv@example.com", 11L, "XOA_HET", "Thử thao tác lạ", null))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void danhDauBaoNham_tinhLaiSoDem_boQuaLoaiGoiY() {
        QuizAttemptViolation a = violation(1L, "TAB_SWITCH");
        QuizAttemptViolation b = violation(2L, "FULLSCREEN_EXIT");
        QuizAttemptViolation c = violation(3L, "PHONE_DETECTED"); // advisory: không bao giờ tính
        when(violationRepository.findById(1L)).thenReturn(Optional.of(a));
        when(violationRepository.findByAttempt_IdOrderByCreatedAtAsc(11L)).thenReturn(List.of(a, b, c));

        var res = service.setViolationDismissed("gv@example.com", 11L, 1L, true);

        assertThat(a.isDismissed()).isTrue();
        assertThat(res.violationCount()).isEqualTo(1);
        assertThat(attempt.getViolationCount()).isEqualTo(1);
    }

    @Test
    void danhDauBaoNhamViPhamCuaLuotThiKhac_biTuChoi() {
        QuizAttempt khac = new QuizAttempt();
        ReflectionTestUtils.setField(khac, "id", 99L);
        QuizAttemptViolation v = violation(5L, "TAB_SWITCH");
        v.setAttempt(khac);
        when(violationRepository.findById(5L)).thenReturn(Optional.of(v));

        assertThatThrownBy(() -> service.setViolationDismissed("gv@example.com", 11L, 5L, true))
                .isInstanceOf(com.lms.common.exception.ResourceNotFoundException.class);
    }

    private QuizAttemptViolation violation(Long id, String type) {
        QuizAttemptViolation v = new QuizAttemptViolation();
        ReflectionTestUtils.setField(v, "id", id);
        v.setType(type);
        v.setAttempt(attempt);
        return v;
    }
}
