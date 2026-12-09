package com.lms.material.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lms.auth.entity.User;
import com.lms.common.enums.GenStatus;
import com.lms.common.enums.MaterialType;
import com.lms.material.dto.InternalMaterialDto.FinishReq;
import com.lms.material.dto.InternalMaterialDto.QuizDto;
import com.lms.material.entity.MaterialGeneration;
import com.lms.material.entity.Quiz;
import com.lms.material.entity.QuizOption;
import com.lms.material.entity.QuizQuestion;
import com.lms.material.repository.MaterialGenerationRepository;
import com.lms.material.repository.QuizOptionRepository;
import com.lms.material.repository.QuizQuestionRepository;
import com.lms.material.repository.QuizRepository;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** BE là lớp kiểm cuối: câu quiz không có đáp án đúng khớp một lựa chọn thì không được lưu. */
@ExtendWith(MockitoExtension.class)
class InternalMaterialQuizValidationTest {

    @Mock private MaterialGenerationRepository materialGenerationRepository;
    @Mock private QuizRepository quizRepository;
    @Mock private QuizQuestionRepository quizQuestionRepository;
    @Mock private QuizOptionRepository quizOptionRepository;
    @InjectMocks private InternalMaterialService service;

    private MaterialGeneration generation() {
        User u = new User();
        u.setId(5L);
        MaterialGeneration g = new MaterialGeneration();
        g.setUser(u);
        g.setMaterialType(MaterialType.QUIZ);
        return g;
    }

    @Test
    void chiLuuCauCoDapAnDungKhopLuaChon() {
        MaterialGeneration g = generation();
        when(materialGenerationRepository.findById(1L)).thenReturn(Optional.of(g));
        when(quizRepository.save(any(Quiz.class))).thenAnswer(i -> i.getArgument(0));
        when(quizQuestionRepository.save(any(QuizQuestion.class))).thenAnswer(i -> i.getArgument(0));
        List<QuizDto> quizzes = List.of(
                new QuizDto("Câu hợp lệ", List.of("A", "B", "C", "D"), "B"),
                new QuizDto("Đáp án không khớp", List.of("A", "B", "C", "D"), "Một đáp án khác"),
                new QuizDto("Thiếu đáp án", List.of("A", "B"), null),
                new QuizDto(" ", List.of("A", "B"), "A"));

        service.finish(1L, new FinishReq("COMPLETED", null, null, null, quizzes, null));

        ArgumentCaptor<Quiz> quiz = ArgumentCaptor.forClass(Quiz.class);
        verify(quizRepository).save(quiz.capture());
        assertThat(quiz.getValue().getQuestionCount()).isEqualTo(1);
        verify(quizQuestionRepository, times(1)).save(any(QuizQuestion.class));
        ArgumentCaptor<QuizOption> opts = ArgumentCaptor.forClass(QuizOption.class);
        verify(quizOptionRepository, times(4)).save(opts.capture());
        assertThat(opts.getAllValues().stream().filter(QuizOption::getIsCorrect).count()).isEqualTo(1);
        assertThat(g.getStatus()).isEqualTo(GenStatus.COMPLETED);
    }

    @Test
    void khongCauNaoHopLe_danhDauThatBai_khongTaoQuiz() {
        MaterialGeneration g = generation();
        when(materialGenerationRepository.findById(2L)).thenReturn(Optional.of(g));

        service.finish(2L, new FinishReq("COMPLETED", null, null, null,
                List.of(new QuizDto("Sai đáp án", List.of("A", "B"), "Z")), null));

        verify(quizRepository, never()).save(any());
        assertThat(g.getStatus()).isEqualTo(GenStatus.FAILED);
        assertThat(g.getErrorMessage()).isNotBlank();
    }
}
