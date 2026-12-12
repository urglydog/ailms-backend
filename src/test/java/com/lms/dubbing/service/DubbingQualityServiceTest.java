package com.lms.dubbing.service;

import com.lms.auth.entity.User;
import com.lms.catalog.entity.Chapter;
import com.lms.catalog.entity.Course;
import com.lms.catalog.entity.Lesson;
import com.lms.catalog.repository.CourseRepository;
import com.lms.common.exception.AccessDeniedDomainException;
import com.lms.common.exception.ResourceNotFoundException;
import com.lms.dubbing.dto.DubbingQualityDto.TrackSummary;
import com.lms.dubbing.entity.AudioTrack;
import com.lms.dubbing.entity.Transcript;
import com.lms.dubbing.entity.TranscriptSegment;
import com.lms.dubbing.repository.AudioTrackRepository;
import com.lms.dubbing.repository.TranscriptRepository;
import com.lms.dubbing.repository.TranscriptSegmentRepository;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DubbingQualityServiceTest {

    private static final String OWNER = "gv@test.local";

    @Mock private CourseRepository courseRepository;
    @Mock private AudioTrackRepository audioTrackRepository;
    @Mock private TranscriptRepository transcriptRepository;
    @Mock private TranscriptSegmentRepository transcriptSegmentRepository;
    @InjectMocks private DubbingQualityService service;

    private Course course;

    @BeforeEach
    void setUp() {
        User owner = new User();
        owner.setEmail(OWNER);
        course = new Course();
        course.setId(5L);
        course.setInstructor(owner);
        when(courseRepository.findById(5L)).thenReturn(Optional.of(course));
    }

    @Test
    void otherInstructorIsRejected() {
        assertThatThrownBy(() -> service.summarize("khac@test.local", 5L)).isInstanceOf(AccessDeniedDomainException.class);
        assertThatThrownBy(() -> service.detail("khac@test.local", 5L, 1L, "vi-VN")).isInstanceOf(AccessDeniedDomainException.class);
    }

    @Test
    void summarize_countsFlagsAndSeparatesUncheckedTracks() {
        when(audioTrackRepository.findCompletedByCourse(5L)).thenReturn(List.of(track(1L, course), track(2L, course), track(3L, course)));
        when(transcriptSegmentRepository.countQualityFlagsByCourse(5L)).thenReturn(List.of(
                new Object[] {1L, "vi-VN", null, 40L},
                new Object[] {2L, "vi-VN", "", 90L},
                new Object[] {2L, "vi-VN", "MAX_SPEED", 6L},
                new Object[] {2L, "vi-VN", "MAX_SPEED,OVERRUN", 4L},
                new Object[] {3L, "vi-VN", "", 10L}));

        List<TrackSummary> result = service.summarize(OWNER, 5L);

        assertThat(result).extracting(TrackSummary::lessonId).containsExactly(2L, 1L, 3L);
        TrackSummary flagged = result.get(0);
        assertThat(flagged.sentenceCount()).isEqualTo(100);
        assertThat(flagged.flaggedCount()).isEqualTo(10);
        assertThat(flagged.flagCounts()).isEqualTo(Map.of("MAX_SPEED", 10L, "OVERRUN", 4L));
        assertThat(result.get(1).checked()).isFalse();
        assertThat(result.get(2).checked()).isTrue();
    }

    @Test
    void detail_returnsOnlyFlaggedSentencesWithSourceText() {
        when(audioTrackRepository.findByLesson_IdAndLanguage(2L, "vi-VN")).thenReturn(Optional.of(track(2L, course)));
        when(transcriptRepository.findByLesson_IdAndLanguage(2L, "vi-VN")).thenReturn(Optional.of(transcript(20L)));
        when(transcriptRepository.findByLesson_IdAndIsSourceTrue(2L)).thenReturn(Optional.of(transcript(21L)));
        when(transcriptSegmentRepository.findByTranscript_IdOrderBySeqAsc(20L))
                .thenReturn(List.of(segment(1, "Ổn", ""), segment(2, "Nhanh quá", "MAX_SPEED,OVERRUN"), segment(3, "Cũ", null)));
        when(transcriptSegmentRepository.findByTranscript_IdOrderBySeqAsc(21L))
                .thenReturn(List.of(segment(1, "Fine", null), segment(2, "Too fast", null)));

        var detail = service.detail(OWNER, 5L, 2L, "vi-VN");

        assertThat(detail.audioUrl()).isEqualTo("https://cdn.test/2.mp3");
        assertThat(detail.sentences()).singleElement().satisfies(s -> {
            assertThat(s.sourceText()).isEqualTo("Too fast");
            assertThat(s.flags()).containsExactly("MAX_SPEED", "OVERRUN");
        });
    }

    @Test
    void detail_hidesLessonOfAnotherCourse() {
        Course other = new Course();
        other.setId(6L);
        when(audioTrackRepository.findByLesson_IdAndLanguage(9L, "vi-VN")).thenReturn(Optional.of(track(9L, other)));
        assertThatThrownBy(() -> service.detail(OWNER, 5L, 9L, "vi-VN")).isInstanceOf(ResourceNotFoundException.class);
    }

    private static AudioTrack track(Long lessonId, Course course) {
        Chapter chapter = new Chapter();
        chapter.setCourse(course);
        Lesson lesson = new Lesson();
        lesson.setId(lessonId);
        lesson.setTitle("Bài " + lessonId);
        lesson.setChapter(chapter);
        AudioTrack track = new AudioTrack();
        track.setLesson(lesson);
        track.setLanguage("vi-VN");
        track.setFinalUrl("https://cdn.test/" + lessonId + ".mp3");
        return track;
    }

    private static Transcript transcript(Long id) {
        Transcript t = new Transcript();
        t.setId(id);
        return t;
    }

    private static TranscriptSegment segment(int seq, String text, String flags) {
        TranscriptSegment s = new TranscriptSegment();
        s.setSeq(seq);
        s.setText(text);
        s.setQualityFlags(flags);
        return s;
    }
}
