package com.lms.material.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lms.auth.entity.User;
import com.lms.common.enums.QuizType;
import com.lms.material.dto.QuizAttemptDto;
import com.lms.material.entity.Quiz;
import com.lms.material.entity.QuizAttempt;
import com.lms.material.repository.QuizAnswerRepository;
import com.lms.material.repository.QuizAttemptRepository;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** Máy chủ tự kiểm hạn giờ khi nhận bài thi, không phụ thuộc đồng hồ của thí sinh. */
@ExtendWith(MockitoExtension.class)
class QuizDeadlineTest {

    @Mock private QuizAttemptRepository quizAttemptRepository;
    @Mock private QuizAnswerRepository quizAnswerRepository;
    @Mock private org.springframework.context.ApplicationEventPublisher eventPublisher;
    @InjectMocks private QuizService service;

    private Quiz quiz;
    private QuizAttempt attempt;

    @BeforeEach
    void setUp() {
        User user = new User();
        user.setEmail("hs@example.com");
        quiz = new Quiz();
        quiz.setQuizType(QuizType.OFFICIAL_EXAM);
        quiz.setDurationMinutes(30);
        attempt = new QuizAttempt();
        attempt.setUser(user);
        attempt.setQuiz(quiz);
        attempt.setStatus("IN_PROGRESS");
        attempt.setTotalQuestions(10);
        attempt.setScore(BigDecimal.ZERO);
        attempt.setCorrectCount(0);
        when(quizAttemptRepository.findById(1L)).thenReturn(Optional.of(attempt));
    }

    private QuizAttemptDto.SubmitRes submitAfter(int minutes) {
        attempt.setCreatedAt(LocalDateTime.now().minusMinutes(minutes));
        return service.submitAttempt("hs@example.com", 1L, new QuizAttemptDto.SubmitReq(Map.of(5L, List.of(9L))));
    }

    @Test
    void nopSauHanVaKhoangNoi_khongChamDiem_dongLuotThi() {
        QuizAttemptDto.SubmitRes res = submitAfter(33);

        assertThat(res.timedOut()).isTrue();
        assertThat(res.score()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(res.details()).isEmpty();
        assertThat(attempt.getStatus()).isEqualTo("COMPLETED");
        verify(quizAttemptRepository).save(attempt);
        verify(quizAnswerRepository, never()).findByQuizAttempt_Id(any());
    }

    @Test
    void nopTrongKhoangNoi_vanChamBinhThuong() {
        when(quizAnswerRepository.findByQuizAttempt_Id(1L)).thenReturn(List.of());

        assertThat(submitAfter(31).timedOut()).isFalse();
    }

    @Test
    void baiKhongGioiHanGio_khongBiChan() {
        quiz.setDurationMinutes(null);
        when(quizAnswerRepository.findByQuizAttempt_Id(1L)).thenReturn(List.of());

        assertThat(submitAfter(600).timedOut()).isFalse();
    }
}
