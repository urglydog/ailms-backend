package com.lms.material.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.lms.auth.entity.User;
import com.lms.auth.repository.UserRepository;
import com.lms.catalog.entity.Course;
import com.lms.common.exception.AccessDeniedDomainException;
import com.lms.enrollment.repository.EnrollmentRepository;
import com.lms.material.dto.QuizAttemptDto;
import com.lms.material.entity.MaterialGeneration;
import com.lms.material.entity.Quiz;
import com.lms.material.repository.QuizRepository;
import java.time.LocalDateTime;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** C3: thông tin bài thi (số câu, thời gian...) lấy từ máy chủ, chỉ cho người đã ghi danh khóa học. */
@ExtendWith(MockitoExtension.class)
class QuizInfoTest {

    @Mock private QuizRepository quizRepository;
    @Mock private UserRepository userRepository;
    @Mock private EnrollmentRepository enrollmentRepository;
    @Mock private org.springframework.context.ApplicationEventPublisher eventPublisher;
    @InjectMocks private QuizService service;

    private Quiz quiz;

    @BeforeEach
    void setUp() {
        Course course = new Course();
        course.setId(7L);
        MaterialGeneration generation = new MaterialGeneration();
        generation.setCourse(course);
        generation.setTitle("Đề thi chương 1");
        quiz = new Quiz();
        quiz.setId(3L);
        quiz.setIsOfficial(true);
        quiz.setMaterialGeneration(generation);
        quiz.setQuestionCount(20);
        quiz.setDurationMinutes(30);
        quiz.setMaxAttempts(2);
        quiz.setStartTime(LocalDateTime.of(2026, 12, 1, 8, 0));
        quiz.setIsProctored(true);
        User user = new User();
        user.setId(5L);
        when(userRepository.findByEmail("hs@example.com")).thenReturn(Optional.of(user));
        when(quizRepository.findById(3L)).thenReturn(Optional.of(quiz));
    }

    @Test
    void nguoiDaGhiDanh_nhanDuThongTin() {
        when(enrollmentRepository.existsByUser_IdAndCourse_Id(5L, 7L)).thenReturn(true);
        quiz.setRandomPickCount(10);

        QuizAttemptDto.QuizInfoRes info = service.getQuizInfo("hs@example.com", 3L);

        assertThat(info.title()).isEqualTo("Đề thi chương 1");
        assertThat(info.questionCount()).isEqualTo(10);
        assertThat(info.durationMinutes()).isEqualTo(30);
        assertThat(info.maxAttempts()).isEqualTo(2);
        assertThat(info.startTime()).startsWith("2026-12-01T08:00");
        assertThat(info.endTime()).isNull();
        assertThat(info.isProctored()).isTrue();
    }

    @Test
    void khongRutNgauNhien_laySoCauCuaBai() {
        when(enrollmentRepository.existsByUser_IdAndCourse_Id(5L, 7L)).thenReturn(true);

        assertThat(service.getQuizInfo("hs@example.com", 3L).questionCount()).isEqualTo(20);
    }

    @Test
    void chuaGhiDanh_biTuChoi() {
        when(enrollmentRepository.existsByUser_IdAndCourse_Id(5L, 7L)).thenReturn(false);

        assertThatThrownBy(() -> service.getQuizInfo("hs@example.com", 3L))
                .isInstanceOf(AccessDeniedDomainException.class);
    }

    @Test
    void khongPhaiBaiChinhThuc_biTuChoi() {
        quiz.setIsOfficial(false);

        assertThatThrownBy(() -> service.getQuizInfo("hs@example.com", 3L))
                .isInstanceOf(AccessDeniedDomainException.class);
    }
}
