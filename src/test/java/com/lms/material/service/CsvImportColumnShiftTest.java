package com.lms.material.service;

import com.lms.auth.entity.User;
import com.lms.catalog.entity.Course;
import com.lms.material.entity.Flashcard;
import com.lms.material.entity.FlashcardDeck;
import com.lms.material.entity.MaterialGeneration;
import com.lms.material.entity.Quiz;
import com.lms.material.entity.QuizOption;
import com.lms.material.entity.QuizQuestion;
import com.lms.material.repository.FlashcardDeckRepository;
import com.lms.material.repository.FlashcardRepository;
import com.lms.material.repository.QuizOptionRepository;
import com.lms.material.repository.QuizQuestionRepository;
import com.lms.material.repository.QuizRepository;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Nhập CSV: dòng bị lệch cột (dấu phẩy không đặt trong ngoặc kép) phải báo lỗi, không được lưu thành câu hỏi hay thẻ hỏng. */
@ExtendWith(MockitoExtension.class)
class CsvImportColumnShiftTest {

    private static final String EMAIL = "gv@test.local";

    @Mock private QuizRepository quizRepository;
    @Mock private QuizQuestionRepository quizQuestionRepository;
    @Mock private QuizOptionRepository quizOptionRepository;
    @Mock private FlashcardRepository flashcardRepository;
    @Mock private FlashcardDeckRepository flashcardDeckRepository;

    @InjectMocks private QuizService quizService;
    @InjectMocks private FlashcardService flashcardService;

    private static MockMultipartFile csv(String... lines) {
        return new MockMultipartFile("file", "a.csv", "text/csv",
                String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
    }

    private static MaterialGeneration generation() {
        User instructor = new User();
        instructor.setEmail(EMAIL);
        Course course = new Course();
        course.setInstructor(instructor);
        MaterialGeneration generation = new MaterialGeneration();
        generation.setCourse(course);
        generation.setUser(instructor);
        return generation;
    }

    @Test
    void quizRejectsShiftedRowsAndKeepsValidOnes() {
        Quiz quiz = new Quiz();
        quiz.setMaterialGeneration(generation());
        when(quizRepository.findById(1L)).thenReturn(Optional.of(quiz));
        when(quizQuestionRepository.findByQuiz_IdOrderByDisplayOrderAsc(1L)).thenReturn(List.of());

        var result = quizService.addQuestionsFromCsv(EMAIL, 1L, csv(
                "Question Type,Question Text,Option A,Option B,Option C,Option D,Correct Answer,Explanation",
                "SINGLE,\"Trong Git, lệnh nào tải code?\",git push,git commit,git pull,git add,C,",
                "SINGLE,Trong Git, lệnh nào tải code?,git push,git commit,git pull,git add,C",
                "SINGLE,Trong Git, lệnh nào tải code?,git push,git commit,git pull,git add,C,",
                "MULTI,Ngôn ngữ OOP?,Java,C,Python,HTML,A,C,",
                "SINGLE,Cổng HTTP?,21,80,,,D,",
                "SINGLE,Cổng HTTP?,21,80,443,8080,\"A,B\",",
                "SINGLE,Thiếu cột,21,80",
                ",,,,,,,",
                "MULTI,Ngôn ngữ OOP?,Java,C,Python,HTML,\"A,C\",Giải thích"));

        assertEquals(2, result.importedCount());
        assertEquals(6, result.errors().size());
        verify(quizQuestionRepository, times(2)).save(any(QuizQuestion.class));
        ArgumentCaptor<QuizOption> options = ArgumentCaptor.forClass(QuizOption.class);
        verify(quizOptionRepository, times(8)).save(options.capture());
        assertEquals(3, options.getAllValues().stream().filter(QuizOption::getIsCorrect).count());
    }

    @Test
    void flashcardRejectsRowsSplitByUnquotedComma() {
        FlashcardDeck deck = new FlashcardDeck();
        deck.setMaterialGeneration(generation());
        when(flashcardDeckRepository.findByMaterialGeneration_Id(1L)).thenReturn(Optional.of(deck));

        var result = flashcardService.addFlashcardsFromCsv(EMAIL, 1L, csv(
                "front,back",
                "OS,\"Hệ điều hành, quản lý phần cứng\"",
                "OS,Hệ điều hành, quản lý phần cứng",
                "Kernel,",
                ",,",
                "DNS,Hệ thống tên miền,"));

        assertEquals(2, result.importedCount());
        assertEquals(2, result.errors().size());
        verify(flashcardRepository, times(2)).save(any(Flashcard.class));
    }
}
