package com.lms.dubbing.service;

import com.lms.catalog.entity.Lesson;
import com.lms.catalog.repository.LessonRepository;
import com.lms.dubbing.dto.InternalDubbingDto.SegmentDto;
import com.lms.dubbing.entity.Transcript;
import com.lms.dubbing.entity.TranscriptSegment;
import com.lms.dubbing.repository.TranscriptRepository;
import com.lms.dubbing.repository.TranscriptSegmentRepository;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TranscriptPersistenceServiceTest {

    @Mock private TranscriptRepository transcriptRepository;
    @Mock private TranscriptSegmentRepository transcriptSegmentRepository;
    @Mock private LessonRepository lessonRepository;
    @InjectMocks private TranscriptPersistenceService service;

    /** Bản dịch có sẵn (do sinh học liệu) rồi lồng tiếng gửi lại: cập nhật câu cũ, không chèn trùng seq. */
    @Test
    void saveTargetSegments_updatesExistingSeqInsteadOfInsertingDuplicate() {
        Lesson lesson = new Lesson();
        lesson.setId(9L);
        Transcript transcript = new Transcript();
        transcript.setId(3L);
        TranscriptSegment old = new TranscriptSegment();
        old.setSeq(1);
        old.setText("cũ");
        when(transcriptRepository.findByLesson_IdAndLanguage(9L, "vi-VN")).thenReturn(Optional.of(transcript));
        when(transcriptRepository.save(transcript)).thenReturn(transcript);
        when(transcriptSegmentRepository.findByTranscript_IdOrderBySeqAsc(3L)).thenReturn(List.of(old));

        service.saveTargetSegments(lesson, "vi-VN", List.of(segment(1, "mới"), segment(2, "hai")));

        ArgumentCaptor<TranscriptSegment> saved = ArgumentCaptor.forClass(TranscriptSegment.class);
        verify(transcriptSegmentRepository, times(2)).save(saved.capture());
        assertThat(saved.getAllValues().get(0)).isSameAs(old);
        assertThat(old.getText()).isEqualTo("mới");
        assertThat(transcript.getFullText()).isEqualTo("mới hai");
        verify(transcriptRepository, times(2)).save(any(Transcript.class));
    }

    private static SegmentDto segment(int seq, String text) {
        return new SegmentDto(seq, BigDecimal.valueOf(seq), BigDecimal.valueOf(seq + 1), text, null, null, null, null);
    }

    /** Cờ chất lượng luôn theo lần chạy mới nhất; bản trước khi rút gọn chỉ mất khi câu thật sự đổi. */
    @Test
    void saveTargetSegments_replacesFlagsAndKeepsOriginalTextWhileSentenceIsUnchanged() {
        Lesson lesson = new Lesson();
        lesson.setId(9L);
        Transcript transcript = new Transcript();
        transcript.setId(3L);
        TranscriptSegment old = new TranscriptSegment();
        old.setSeq(1);
        old.setText("gọn");
        old.setOriginalText("bản đầy đủ");
        old.setQualityFlags("OVERRUN");
        when(transcriptRepository.findByLesson_IdAndLanguage(9L, "vi-VN")).thenReturn(Optional.of(transcript));
        when(transcriptRepository.save(transcript)).thenReturn(transcript);
        when(transcriptSegmentRepository.findByTranscript_IdOrderBySeqAsc(3L)).thenReturn(List.of(old));

        service.saveTargetSegments(lesson, "vi-VN", List.of(segment(1, "gọn")));
        assertThat(old.getOriginalText()).isEqualTo("bản đầy đủ");
        assertThat(old.getQualityFlags()).isNull();

        service.saveTargetSegments(lesson, "vi-VN", List.of(
                new SegmentDto(1, BigDecimal.ONE, BigDecimal.TEN, "câu khác", null, null, "MAX_SPEED,OVERRUN", null)));
        assertThat(old.getOriginalText()).isNull();
        assertThat(old.getQualityFlags()).isEqualTo("MAX_SPEED,OVERRUN");
    }
}
