package com.lms.material.service;

import com.lms.material.service.StudentStudyPlanService.LessonInfo;
import com.lms.material.service.StudentStudyPlanService.PlanDay;
import com.lms.material.service.StudentStudyPlanService.PlanLesson;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.IsoFields;
import java.util.*;

/**
 * Kiểm tra lộ trình học do AI sinh ra trước khi lưu — AI chỉ là người ĐỀ XUẤT, mã nguồn mới là người chốt.
 *
 * <p>Vì sao cần: trước đây BE lưu nguyên JSON AI trả về nếu cú pháp hợp lệ. AI có thể bỏ sót bài, lặp bài, bịa
 * {@code lesson_id}, xếp ngày lùi hoặc vượt hạn, hoặc làm tròn số phút sai. Khi có bất kỳ lỗi nào, {@link #problems}
 * trả về mô tả và dịch vụ dùng {@link #buildDeterministic} (thuật toán cố định, 0 chi phí AI) thay thế.
 * {@link #normalize} luôn ghi đè tiêu đề và số phút bằng dữ liệu thật trong DB (làm tròn LÊN, không làm tròn xuống).
 */
final class StudyPlanValidator {

    private StudyPlanValidator() {}

    static int minutesCeil(Integer durationSec) {
        int sec = (durationSec == null || durationSec <= 0) ? 600 : durationSec;
        return (sec + 59) / 60;
    }

    /** Danh sách lỗi (rỗng = hợp lệ). */
    static List<String> problems(List<PlanDay> days, List<LessonInfo> expected, LocalDate today, LocalDate targetDate, int hoursPerWeek) {
        List<String> out = new ArrayList<>();
        if (days == null || days.isEmpty()) {
            out.add("Lộ trình rỗng");
            return out;
        }
        Map<Long, LessonInfo> expectedById = new LinkedHashMap<>();
        for (LessonInfo l : expected) {
            expectedById.put(l.getId(), l);
        }
        Set<Long> seen = new HashSet<>();
        LocalDate prev = null;
        Map<String, Integer> minutesPerWeek = new HashMap<>();

        for (PlanDay d : days) {
            LocalDate date;
            try {
                date = LocalDate.parse(d.getDate());
            } catch (DateTimeParseException | NullPointerException e) {
                out.add("Ngày không hợp lệ: " + d.getDate());
                continue;
            }
            if (date.isBefore(today) || date.isAfter(targetDate)) {
                out.add("Ngày ngoài khoảng cho phép: " + date);
            }
            if (prev != null && !date.isAfter(prev)) {
                out.add("Ngày không tăng dần: " + date);
            }
            prev = date;
            if (d.getLessons() == null || d.getLessons().isEmpty()) {
                out.add("Ngày không có bài: " + date);
                continue;
            }
            for (PlanLesson pl : d.getLessons()) {
                LessonInfo info = pl.getLesson_id() == null ? null : expectedById.get(pl.getLesson_id());
                if (info == null) {
                    out.add("Bài không thuộc danh sách cần học: " + pl.getLesson_id());
                    continue;
                }
                if (!seen.add(pl.getLesson_id())) {
                    out.add("Bài bị lặp: " + pl.getLesson_id());
                }
                String week = date.get(IsoFields.WEEK_BASED_YEAR) + "-" + date.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
                minutesPerWeek.merge(week, minutesCeil(info.getDurationSec()), Integer::sum);
            }
        }
        for (Long id : expectedById.keySet()) {
            if (!seen.contains(id)) {
                out.add("Thiếu bài: " + id);
            }
        }
        // Một bài dài hơn cả ngân sách tuần thì không thể tránh vượt; chỉ báo lỗi khi tuần vượt mà có cách xếp tốt hơn.
        int weeklyCap = hoursPerWeek * 60;
        int longestLesson = expected.stream().mapToInt(l -> minutesCeil(l.getDurationSec())).max().orElse(0);
        for (Map.Entry<String, Integer> e : minutesPerWeek.entrySet()) {
            if (e.getValue() > weeklyCap && e.getValue() > longestLesson) {
                out.add("Tuần " + e.getKey() + " vượt " + hoursPerWeek + " giờ");
            }
        }
        return out;
    }

    /** Ghi đè tiêu đề/số phút bằng dữ liệu thật (làm tròn lên), giới hạn độ dài mục tiêu. */
    static List<PlanDay> normalize(List<PlanDay> days, List<LessonInfo> expected) {
        Map<Long, LessonInfo> byId = new HashMap<>();
        for (LessonInfo l : expected) {
            byId.put(l.getId(), l);
        }
        for (PlanDay d : days) {
            if (d.getObjective() != null && d.getObjective().length() > 200) {
                d.setObjective(d.getObjective().substring(0, 200));
            }
            for (PlanLesson pl : d.getLessons()) {
                LessonInfo info = byId.get(pl.getLesson_id());
                if (info != null) {
                    pl.setTitle(info.getTitle());
                    pl.setDuration_minutes(minutesCeil(info.getDurationSec()));
                }
            }
        }
        return days;
    }

    /**
     * Lộ trình tất định: giữ nguyên thứ tự chương → bài, mỗi ngày chỉ gồm bài của cùng 1 chương, ngân sách mỗi ngày =
     * max(giờ/tuần ÷ 7, tổng thời lượng ÷ số ngày còn lại) giống {@code reschedulePlan}.
     */
    static List<PlanDay> buildDeterministic(List<LessonInfo> lessons, LocalDate today, LocalDate targetDate, int hoursPerWeek) {
        long availableDays = Math.max(1, java.time.temporal.ChronoUnit.DAYS.between(today, targetDate) + 1);
        long totalSec = lessons.stream().mapToLong(l -> minutesCeil(l.getDurationSec()) * 60L).sum();
        long dailyBudgetSec = Math.max(hoursPerWeek * 3600L / 7, (long) Math.ceil((double) totalSec / availableDays));

        List<PlanDay> days = new ArrayList<>();
        List<PlanLesson> current = new ArrayList<>();
        String currentChapter = null;
        long currentSec = 0;
        int dayIndex = 0;
        for (LessonInfo l : lessons) {
            long sec = minutesCeil(l.getDurationSec()) * 60L;
            boolean newChapter = currentChapter != null && !Objects.equals(currentChapter, l.getChapterTitle());
            boolean overBudget = currentSec + sec > dailyBudgetSec;
            if (!current.isEmpty() && (newChapter || overBudget) && dayIndex + 1 < availableDays) {
                days.add(day(today.plusDays(dayIndex), current, currentChapter));
                dayIndex++;
                current = new ArrayList<>();
                currentSec = 0;
            }
            current.add(new PlanLesson(l.getId(), l.getTitle(), minutesCeil(l.getDurationSec())));
            currentChapter = l.getChapterTitle();
            currentSec += sec;
        }
        if (!current.isEmpty()) {
            days.add(day(today.plusDays(dayIndex), current, currentChapter));
        }
        return days;
    }

    private static PlanDay day(LocalDate date, List<PlanLesson> lessons, String chapterTitle) {
        PlanDay d = new PlanDay();
        d.setDate(date.toString());
        d.setLessons(new ArrayList<>(lessons));
        d.setObjective(chapterTitle == null || chapterTitle.isBlank() ? "Học các bài trong khóa" : "Học " + chapterTitle);
        return d;
    }
}
