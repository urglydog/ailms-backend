package com.lms.dubbing.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** Chất lượng bản lồng tiếng cho giảng viên xem lại (cờ do AI Worker kiểm bằng code, xem {@code TranscriptSegment#qualityFlags}). */
public class DubbingQualityDto {

    /** Một bản lồng tiếng (bài học + ngôn ngữ). {@code checked=false}: tạo trước khi có bộ kiểm, chưa biết tốt hay xấu. */
    public record TrackSummary(
            Long lessonId,
            String lessonTitle,
            String language,
            boolean checked,
            long sentenceCount,
            long flaggedCount,
            Map<String, Long> flagCounts
    ) {}

    public record FlaggedSentence(
            Integer seq,
            BigDecimal startSec,
            BigDecimal endSec,
            String sourceText,
            String text,
            /** Bản dịch đầy đủ trước khi AI rút gọn; null nếu không rút gọn. */
            String originalText,
            List<String> flags
    ) {}

    public record TrackDetail(String audioUrl, List<FlaggedSentence> sentences) {}
}
