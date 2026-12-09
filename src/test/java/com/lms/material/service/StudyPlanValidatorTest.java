package com.lms.material.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.lms.material.service.StudentStudyPlanService.LessonInfo;
import com.lms.material.service.StudentStudyPlanService.PlanDay;
import com.lms.material.service.StudentStudyPlanService.PlanLesson;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Lộ trình AI chỉ là đề xuất: thiếu/lặp/bịa bài, sai ngày, vượt giờ tuần đều bị phát hiện; bản tất định luôn đủ bài. */
class StudyPlanValidatorTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 9);
    private static final LocalDate TARGET = TODAY.plusDays(20);

    private List<LessonInfo> lessons() {
        return List.of(
                new LessonInfo(1L, "Giới thiệu", 375, "Chương 1"),
                new LessonInfo(2L, "Cài đặt", 600, "Chương 1"),
                new LessonInfo(3L, "Component", 1200, "Chương 2"));
    }

    private PlanDay day(LocalDate d, long... ids) {
        PlanDay pd = new PlanDay();
        pd.setDate(d.toString());
        List<PlanLesson> ls = new ArrayList<>();
        for (long id : ids) {
            ls.add(new PlanLesson(id, "x", 1));
        }
        pd.setLessons(ls);
        pd.setObjective("Mục tiêu");
        return pd;
    }

    @Test
    void lichDungThuTuDuBai_hopLe() {
        List<PlanDay> days = List.of(day(TODAY, 1, 2), day(TODAY.plusDays(1), 3));
        assertThat(StudyPlanValidator.problems(days, lessons(), TODAY, TARGET, 5)).isEmpty();
    }

    @Test
    void thieuBai_biPhatHien() {
        List<PlanDay> days = List.of(day(TODAY, 1, 2));
        assertThat(StudyPlanValidator.problems(days, lessons(), TODAY, TARGET, 5)).anyMatch(p -> p.contains("Thiếu bài"));
    }

    @Test
    void lapBaiVaBaiBia_biPhatHien() {
        List<PlanDay> days = List.of(day(TODAY, 1, 2), day(TODAY.plusDays(1), 3, 1, 99));
        List<String> p = StudyPlanValidator.problems(days, lessons(), TODAY, TARGET, 5);
        assertThat(p).anyMatch(s -> s.contains("lặp")).anyMatch(s -> s.contains("không thuộc"));
    }

    @Test
    void ngayLuiHoacVuotHan_biPhatHien() {
        List<PlanDay> lui = List.of(day(TODAY.plusDays(2), 1, 2), day(TODAY.plusDays(1), 3));
        assertThat(StudyPlanValidator.problems(lui, lessons(), TODAY, TARGET, 5)).anyMatch(s -> s.contains("tăng dần"));
        List<PlanDay> quaHan = List.of(day(TODAY, 1, 2), day(TARGET.plusDays(1), 3));
        assertThat(StudyPlanValidator.problems(quaHan, lessons(), TODAY, TARGET, 5)).anyMatch(s -> s.contains("ngoài khoảng"));
    }

    @Test
    void tuanVuotGioCamKet_biPhatHien() {
        // 3 bài × 60 phút = 180 phút trong cùng một tuần, vượt cam kết 2 giờ (120 phút)
        List<LessonInfo> long3 = List.of(
                new LessonInfo(1L, "A", 3600, "C1"), new LessonInfo(2L, "B", 3600, "C1"), new LessonInfo(3L, "C", 3600, "C1"));
        LocalDate monday = LocalDate.of(2026, 12, 14);
        List<PlanDay> days = List.of(day(monday, 1, 2, 3));
        assertThat(StudyPlanValidator.problems(days, long3, monday, monday.plusDays(10), 2)).anyMatch(s -> s.contains("vượt"));
    }

    @Test
    void normalize_ghiDeSoPhutLamTronLen_vaTieuDeThat() {
        List<PlanDay> days = StudyPlanValidator.normalize(List.of(day(TODAY, 1, 2, 3)), lessons());
        PlanLesson first = days.get(0).getLessons().get(0);
        assertThat(first.getTitle()).isEqualTo("Giới thiệu");
        assertThat(first.getDuration_minutes()).isEqualTo(7); // 375 giây = 6,25 phút → làm tròn LÊN 7
    }

    @Test
    void tatDinh_duBaiKhongLap_moiNgayMotChuong_trongHan() {
        List<PlanDay> days = StudyPlanValidator.buildDeterministic(lessons(), TODAY, TARGET, 5);
        assertThat(StudyPlanValidator.problems(days, lessons(), TODAY, TARGET, 5)).isEmpty();
        // Chương 1 (bài 1,2) và Chương 2 (bài 3) không chung ngày.
        for (PlanDay d : days) {
            boolean ch1 = d.getLessons().stream().anyMatch(l -> l.getLesson_id() <= 2);
            boolean ch2 = d.getLessons().stream().anyMatch(l -> l.getLesson_id() == 3);
            assertThat(ch1 && ch2).isFalse();
        }
    }
}
