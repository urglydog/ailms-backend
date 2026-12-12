package com.lms.dubbing.service;

import com.lms.catalog.entity.Course;
import com.lms.catalog.entity.Lesson;
import com.lms.catalog.repository.CourseRepository;
import com.lms.common.exception.AccessDeniedDomainException;
import com.lms.common.exception.ResourceNotFoundException;
import com.lms.dubbing.dto.DubbingQualityDto.FlaggedSentence;
import com.lms.dubbing.dto.DubbingQualityDto.TrackDetail;
import com.lms.dubbing.dto.DubbingQualityDto.TrackSummary;
import com.lms.dubbing.entity.AudioTrack;
import com.lms.dubbing.entity.Transcript;
import com.lms.dubbing.entity.TranscriptSegment;
import com.lms.dubbing.repository.AudioTrackRepository;
import com.lms.dubbing.repository.TranscriptRepository;
import com.lms.dubbing.repository.TranscriptSegmentRepository;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Cho giảng viên sở hữu khóa xem câu lồng tiếng nào cần kiểm tra lại. Chỉ đọc, không gọi AI. */
@Service
@RequiredArgsConstructor
public class DubbingQualityService {

    private final CourseRepository courseRepository;
    private final AudioTrackRepository audioTrackRepository;
    private final TranscriptRepository transcriptRepository;
    private final TranscriptSegmentRepository transcriptSegmentRepository;

    /** Các bản lồng tiếng đã xong của khóa, bản nhiều câu cần xem nhất đứng đầu. */
    @Transactional(readOnly = true)
    public List<TrackSummary> summarize(String email, Long courseId) {
        requireOwner(email, courseId);
        Map<String, List<Object[]>> byTrack = transcriptSegmentRepository.countQualityFlagsByCourse(courseId).stream()
                .collect(Collectors.groupingBy(row -> key((Long) row[0], (String) row[1])));

        List<TrackSummary> result = new ArrayList<>();
        for (AudioTrack track : audioTrackRepository.findCompletedByCourse(courseId)) {
            Lesson lesson = track.getLesson();
            long total = 0;
            long flagged = 0;
            boolean checked = false;
            Map<String, Long> counts = new TreeMap<>();
            for (Object[] row : byTrack.getOrDefault(key(lesson.getId(), track.getLanguage()), List.of())) {
                long sentences = (Long) row[3];
                List<String> flags = parse((String) row[2]);
                total += sentences;
                checked |= row[2] != null;
                if (!flags.isEmpty()) {
                    flagged += sentences;
                    flags.forEach(flag -> counts.merge(flag, sentences, Long::sum));
                }
            }
            result.add(new TrackSummary(lesson.getId(), lesson.getTitle(), track.getLanguage(), checked, total, flagged, counts));
        }
        result.sort(Comparator.comparingLong(TrackSummary::flaggedCount).reversed()
                .thenComparing(TrackSummary::lessonId).thenComparing(TrackSummary::language));
        return result;
    }

    @Transactional(readOnly = true)
    public TrackDetail detail(String email, Long courseId, Long lessonId, String language) {
        requireOwner(email, courseId);
        AudioTrack track = audioTrackRepository.findByLesson_IdAndLanguage(lessonId, language)
                // Bài của khóa khác: báo như không tồn tại, không để dò mã bài.
                .filter(t -> t.getLesson().getChapter().getCourse().getId().equals(courseId))
                .orElseThrow(() -> new ResourceNotFoundException("AudioTrack", lessonId));
        Transcript target = transcriptRepository.findByLesson_IdAndLanguage(lessonId, language).orElse(null);
        if (target == null) {
            return new TrackDetail(track.getFinalUrl(), List.of());
        }
        Map<Integer, String> sourceBySeq = new HashMap<>();
        transcriptRepository.findByLesson_IdAndIsSourceTrue(lessonId).ifPresent(source ->
                transcriptSegmentRepository.findByTranscript_IdOrderBySeqAsc(source.getId())
                        .forEach(s -> sourceBySeq.put(s.getSeq(), s.getText())));
        List<FlaggedSentence> sentences = transcriptSegmentRepository.findByTranscript_IdOrderBySeqAsc(target.getId()).stream()
                .filter(s -> !parse(s.getQualityFlags()).isEmpty())
                .map(s -> toSentence(s, sourceBySeq.get(s.getSeq())))
                .toList();
        return new TrackDetail(track.getFinalUrl(), sentences);
    }

    private static FlaggedSentence toSentence(TranscriptSegment s, String sourceText) {
        return new FlaggedSentence(s.getSeq(), s.getStartSec(), s.getEndSec(), sourceText, s.getText(), s.getOriginalText(),
                parse(s.getQualityFlags()));
    }

    private void requireOwner(String email, Long courseId) {
        Course course = courseRepository.findById(courseId).orElseThrow(() -> new ResourceNotFoundException("Course", courseId));
        if (!course.getInstructor().getEmail().equals(email)) {
            throw new AccessDeniedDomainException("Bạn không phải giảng viên của khóa học này");
        }
    }

    private static List<String> parse(String flags) {
        return flags == null || flags.isBlank() ? List.of() : Arrays.asList(flags.split(","));
    }

    private static String key(Long lessonId, String language) {
        return lessonId + "|" + language;
    }
}
