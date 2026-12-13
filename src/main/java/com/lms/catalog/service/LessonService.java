package com.lms.catalog.service;

import com.lms.common.util.SafeErrors;
import com.lms.catalog.dto.LessonDto.*;
import com.lms.catalog.entity.Chapter;
import com.lms.catalog.entity.Course;
import com.lms.catalog.entity.Lesson;
import com.lms.catalog.entity.LessonDocument;
import com.lms.catalog.repository.ChapterRepository;
import com.lms.catalog.repository.LessonDocumentRepository;
import com.lms.catalog.repository.LessonRepository;
import com.lms.common.exception.AccessDeniedDomainException;
import com.lms.common.exception.BusinessRuleViolationException;
import com.lms.common.exception.InvalidRequestException;
import com.lms.common.exception.ResourceNotFoundException;
import com.lms.common.util.CacheEvictionHelper;
import com.lms.common.enums.CourseStatus;
import com.lms.common.media.FfprobeService;
import com.lms.common.media.YoutubeMetadataService;
import com.lms.common.storage.StorageService;
import com.lms.dubbing.service.TranscriptExtractionService;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * Quản lý bài học — metadata (F2.1, UC33) + video (Giai đoạn 4, UC34).
 * Mọi thao tác ghi kiểm ownership qua {@code lesson.getChapter().getCourse().getInstructor()}.
 */
@Service
@RequiredArgsConstructor
public class LessonService {

    /** BR-CHUNK-01: thời lượng bài giảng cho phép 1–180 phút. */
    private static final int MIN_DURATION_SEC = 60;
    private static final int MAX_DURATION_SEC = 180 * 60;

    private final LessonRepository lessonRepository;
    private final ChapterRepository chapterRepository;
    private final LessonDocumentRepository lessonDocumentRepository;
    private final StorageService storageService;
    private final FfprobeService ffprobeService;
    private final YoutubeMetadataService youtubeMetadataService;
    private final TranscriptExtractionService transcriptExtractionService;
    private final CourseEmbeddingService courseEmbeddingService;
    private final CacheEvictionHelper cacheEvictionHelper;
    private final CourseEditReviewService courseEditReviewService;

    @Transactional
    public Res create(String instructorEmail, Long chapterId, CreateReq req) {
        Chapter chapter = loadOwnedChapter(chapterId, instructorEmail);

        Lesson lesson = new Lesson();
        lesson.setTitle(req.title());
        lesson.setChapter(chapter);
        lesson.setDisplayOrder((int) lessonRepository.findByChapterIdOrderByDisplayOrderAsc(chapterId).size());
        lesson.setStatus("DRAFT");
        lesson.setIsPreview(false);

        Res res = mapToRes(lessonRepository.save(lesson));
        courseEmbeddingService.requestEmbedding(chapter.getCourse()); // UC49 nâng cấp — tên bài ảnh hưởng semantic search
        cacheEvictionHelper.evictCourseCacheAfterCommit(chapter.getCourse().getSlug());
        return res;
    }

    @Transactional
    public Res update(String instructorEmail, Long lessonId, UpdateReq req) {
        Lesson lesson = loadOwnedLesson(lessonId, instructorEmail);
        lesson.setTitle(req.title());
        lesson.setIsPreview(req.isPreview());
        lesson.setDescription(req.description());
        Res res = mapToRes(lessonRepository.save(lesson));
        courseEmbeddingService.requestEmbedding(lesson.getChapter().getCourse());
        cacheEvictionHelper.evictCourseCacheAfterCommit(lesson.getChapter().getCourse().getSlug());
        return res;
    }

    @Transactional
    public void delete(String instructorEmail, Long lessonId) {
        Lesson lesson = loadOwnedLesson(lessonId, instructorEmail);
        deleteCascade(lesson);
        cacheEvictionHelper.evictCourseCacheAfterCommit(lesson.getChapter().getCourse().getSlug());
    }

    /**
     * Xoá bài học VÀ toàn bộ dữ liệu phụ thuộc trên B2 (video + tài liệu đính kèm) trước khi xoá
     * bản ghi — bảng không có {@code ON DELETE CASCADE} ở tầng DB (composition có chủ đích, xem
     * migration) nên phải tự dọn theo thứ tự con trước cha. Package-private: cũng được
     * {@link ChapterService} và {@link CourseService} gọi lại khi xoá cả chương/khóa học, tránh
     * nhân đôi logic dọn B2 ở 3 nơi.
     */
    void deleteCascade(Lesson lesson) {
        List<LessonDocument> documents = lessonDocumentRepository.findByLesson_IdOrderByIdAsc(lesson.getId());
        documents.forEach(doc -> storageService.delete(StorageService.extractKeyFromUrl(doc.getFileUrl())));
        lessonDocumentRepository.deleteAll(documents);

        if ("UPLOAD".equals(lesson.getVideoSource()) && lesson.getVideoUrl() != null) {
            storageService.delete(StorageService.extractKeyFromUrl(lesson.getVideoUrl()));
        }
        lessonRepository.delete(lesson);
    }

    @Transactional
    public void reorder(String instructorEmail, Long chapterId, ReorderReq req) {
        loadOwnedChapter(chapterId, instructorEmail);
        List<Lesson> lessons = lessonRepository.findByChapterIdOrderByDisplayOrderAsc(chapterId);
        Map<Long, Lesson> byId = new HashMap<>();
        lessons.forEach(lesson -> byId.put(lesson.getId(), lesson));

        if (!byId.keySet().equals(new HashSet<>(req.orderedIds()))) {
            throw new InvalidRequestException("Danh sách thứ tự không khớp với các bài học hiện có");
        }

        for (int i = 0; i < req.orderedIds().size(); i++) {
            Lesson lesson = byId.get(req.orderedIds().get(i));
            lesson.setDisplayOrder(i);
            lessonRepository.save(lesson);
        }
        Course course = byId.values().stream().findFirst().map(lesson -> lesson.getChapter().getCourse()).orElse(null);
        if (course != null) {
            cacheEvictionHelper.evictCourseCacheAfterCommit(course.getSlug());
        }
    }

    /** MP4/MOV (ISO base media) luôn có hộp "ftyp" ở byte 4–7. */
    static boolean hasIsoMediaSignature(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            byte[] head = in.readNBytes(12);
            return head.length >= 8 && head[4] == 'f' && head[5] == 't' && head[6] == 'y' && head[7] == 'p';
        } catch (IOException e) {
            return false;
        }
    }

    /** F4.1 (UC34) — nạp MP4 trực tiếp lên B2, lấy durationSec thật bằng ffprobe. */
    @Transactional
    public Res uploadVideo(String instructorEmail, Long lessonId, MultipartFile file) {
        Lesson lesson = loadOwnedLesson(lessonId, instructorEmail);
        requireNoExistingVideo(lesson);

        if (file.isEmpty()) {
            throw new InvalidRequestException("File video trống");
        }
        String contentType = file.getContentType();
        String filename = file.getOriginalFilename();
        boolean looksLikeMp4 = "video/mp4".equals(contentType)
                || (filename != null && filename.toLowerCase().endsWith(".mp4"));
        if (!looksLikeMp4) {
            throw new InvalidRequestException("Chỉ chấp nhận file .mp4");
        }

        Path tempFile;
        try {
            tempFile = Files.createTempFile("lesson-video-", ".mp4");
            file.transferTo(tempFile);
        } catch (IOException e) {
            throw new InvalidRequestException("Không đọc được file video. " + SafeErrors.forClient(e));
        }

        // Kiểm chữ ký thật của MP4/MOV (hộp "ftyp" ở byte 4–7), không tin đuôi file/Content-Type: file khác đổi tên .mp4 bị loại
        // ngay, trước khi tốn công chạy ffprobe và tải lên kho lưu trữ.
        if (!hasIsoMediaSignature(tempFile)) {
            try {
                Files.deleteIfExists(tempFile);
            } catch (IOException ignored) {
                // file tạm sẽ được dọn khi hệ điều hành làm sạch thư mục tạm
            }
            throw new InvalidRequestException("File này không phải video MP4 hợp lệ. Bạn vui lòng kiểm tra lại file rồi tải lên lần nữa.");
        }

        try {
            int durationSec = ffprobeService.probeDurationSec(tempFile);
            if (durationSec < MIN_DURATION_SEC || durationSec > MAX_DURATION_SEC) {
                throw new BusinessRuleViolationException(
                        "Thời lượng video phải từ 1 đến 180 phút (hiện tại: " + (durationSec / 60) + " phút)");
            }

            String key = "videos/" + lessonId + "/" + UUID.randomUUID() + ".mp4";
            String url;
            try (InputStream in = Files.newInputStream(tempFile)) {
                url = storageService.upload(key, in, Files.size(tempFile), "video/mp4");
            }

            courseEditReviewService.record(lesson.getChapter().getCourse(), instructorEmail, CourseEditReviewService.VIDEO, lesson.getVideoUrl(), url);
            lesson.setVideoSource("UPLOAD");
            lesson.setVideoUrl(url);
            lesson.setYoutubeId(null);
            clearYoutubeRights(lesson);
            lesson.setDurationSec(durationSec);
            lesson.setStatus("READY");
            Lesson saved = lessonRepository.save(lesson);
            cacheEvictionHelper.evictCourseCacheAfterCommit(saved.getChapter().getCourse().getSlug());
            return mapToRes(saved);
        } catch (IOException e) {
            throw new InvalidRequestException("Không tải được video lên kho lưu trữ. " + SafeErrors.forClient(e));
        } finally {
            try {
                Files.deleteIfExists(tempFile);
            } catch (IOException ignored) {
                // File tạm sẽ được hệ điều hành dọn định kỳ nếu xoá thất bại — không chặn request.
            }
        }
    }

    /** F4.1 (UC34) — dán link YouTube công khai thay cho upload MP4. */
    @Transactional
    public Res setYoutubeVideo(String instructorEmail, Long lessonId, SetYoutubeReq req) {
        Lesson lesson = loadOwnedLesson(lessonId, instructorEmail);
        requireNoExistingVideo(lesson);

        String videoId = youtubeMetadataService.extractVideoId(req.url());
        YoutubeMetadataService.VideoInfo info = youtubeMetadataService.fetchInfo(videoId);
        int durationSec = info.durationSec();
        if (!info.embeddable()) {
            throw new InvalidRequestException(
                    "Video này không cho phép nhúng sang trang web khác nên chưa thể dùng trong bài học. "
                            + "Bạn vui lòng bật cho phép nhúng trong YouTube Studio hoặc chọn một video khác.");
        }
        if (durationSec < MIN_DURATION_SEC || durationSec > MAX_DURATION_SEC) {
            throw new BusinessRuleViolationException(
                    "Thời lượng video phải từ 1 đến 180 phút (hiện tại: " + (durationSec / 60) + " phút)");
        }

        courseEditReviewService.record(lesson.getChapter().getCourse(), instructorEmail, CourseEditReviewService.VIDEO, lesson.getVideoUrl(),
                "https://www.youtube.com/watch?v=" + videoId);
        lesson.setVideoSource("YOUTUBE");
        // Không lưu chuỗi người nhập: AI worker tải video theo đúng videoUrl, nên chỉ lưu địa chỉ chuẩn
        // dựng từ mã video để chuỗi nhập vào không thể trỏ worker tới máy chủ khác (SSRF).
        lesson.setVideoUrl("https://www.youtube.com/watch?v=" + videoId);
        lesson.setYoutubeId(videoId);
        lesson.setYoutubeRightsConfirmedAt(java.time.LocalDateTime.now());
        lesson.setYoutubeLicense(info.license());
        lesson.setYoutubeEmbeddable(info.embeddable());
        lesson.setDurationSec(durationSec);
        lesson.setStatus("READY");
        Lesson saved = lessonRepository.save(lesson);
        cacheEvictionHelper.evictCourseCacheAfterCommit(saved.getChapter().getCourse().getSlug());
        return mapToRes(saved);
    }

    /**
     * UC34 mở rộng — trích script gốc (ASR) ngay khi có video, không đợi ai bấm "Lồng tiếng AI"
     * lần đầu (xem docblock {@link TranscriptExtractionService}). Đẩy Redis sau khi transaction
     * này COMMIT — AI Worker gọi callback đọc `Lesson` qua 1 transaction/kết nối KHÁC, đẩy job
     * trước khi commit có nguy cơ (dù hiếm) worker đọc phải dữ liệu videoUrl chưa kịp ghi.
     *
     * <p>{@code isSynchronizationActive()} false trong unit test thuần Mockito (không có
     * transaction Spring thật bao quanh, {@code @Transactional} bị bỏ qua hoàn toàn khi gọi
     * thẳng service không qua proxy) — {@code registerSynchronization()} sẽ ném
     * {@code IllegalStateException} nếu gọi lúc đó. Rơi về gọi thẳng (không đợi commit) trong
     * trường hợp này vẫn đúng: không có transaction nghĩa là không có gì để "đợi commit" cả.
     */
    private void requestTranscriptExtractionAfterCommit(Lesson lesson) {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            transcriptExtractionService.requestExtraction(lesson);
            return;
        }
        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        transcriptExtractionService.requestExtraction(lesson);
                    }
                }
        );
    }

    /**
     * F4.1 (UC34) — xoá video hiện tại (MP4 hoặc YouTube) để nạp video khác. Bắt buộc phải gọi
     * trước khi đổi nguồn (BR-CHUNK-01 chỉ cho 1 video/bài — {@link #requireNoExistingVideo}
     * chặn upload/dán link mới khi đã có video).
     */
    @Transactional
    public Res deleteVideo(String instructorEmail, Long lessonId) {
        Lesson lesson = loadOwnedLesson(lessonId, instructorEmail);
        if (lesson.getVideoSource() == null) {
            throw new InvalidRequestException("Bài học chưa có video để xoá");
        }
        if ("UPLOAD".equals(lesson.getVideoSource()) && lesson.getVideoUrl() != null) {
            storageService.delete(StorageService.extractKeyFromUrl(lesson.getVideoUrl()));
        }
        courseEditReviewService.record(lesson.getChapter().getCourse(), instructorEmail, CourseEditReviewService.VIDEO, lesson.getVideoUrl(), null);
        lesson.setVideoSource(null);
        lesson.setVideoUrl(null);
        lesson.setYoutubeId(null);
        clearYoutubeRights(lesson);
        lesson.setDurationSec(0);
        lesson.setStatus("DRAFT");
        Lesson saved = lessonRepository.save(lesson);
        cacheEvictionHelper.evictCourseCacheAfterCommit(saved.getChapter().getCourse().getSlug());
        return mapToRes(saved);
    }

    private static void clearYoutubeRights(Lesson lesson) {
        lesson.setYoutubeRightsConfirmedAt(null);
        lesson.setYoutubeLicense(null);
        lesson.setYoutubeEmbeddable(null);
    }

    /** Mỗi bài học chỉ 1 video tại một thời điểm — phải xoá video cũ trước khi đổi nguồn khác. */
    private void requireNoExistingVideo(Lesson lesson) {
        if (lesson.getVideoSource() != null) {
            String sourceLabel = "YOUTUBE".equals(lesson.getVideoSource()) ? "link YouTube" : "MP4 tải lên";
            throw new BusinessRuleViolationException(
                    "Bài học đã có video (" + sourceLabel + ") — xoá video hiện tại trước khi nạp video mới");
        }
    }

    private Chapter loadOwnedChapter(Long chapterId, String instructorEmail) {
        Chapter chapter = chapterRepository.findById(chapterId)
                .orElseThrow(() -> new ResourceNotFoundException("Chapter", chapterId));
        if (!chapter.getCourse().getInstructor().getEmail().equals(instructorEmail)) {
            throw new AccessDeniedDomainException("Bạn không có quyền thao tác trên chương này");
        }
        if (chapter.getCourse().getStatus() == CourseStatus.PENDING || chapter.getCourse().getStatus() == CourseStatus.PUBLISHED) {
            throw new BusinessRuleViolationException("Khóa học đang ở trạng thái không thể chỉnh sửa");
        }
        return chapter;
    }

    /** Package-private: cũng dùng bởi {@link LessonDocumentService} để tránh nhân đôi kiểm ownership. */
    Lesson loadOwnedLesson(Long lessonId, String instructorEmail) {
        Lesson lesson = lessonRepository.findById(lessonId)
                .orElseThrow(() -> new ResourceNotFoundException("Lesson", lessonId));
        if (!lesson.getChapter().getCourse().getInstructor().getEmail().equals(instructorEmail)) {
            throw new AccessDeniedDomainException("Bạn không có quyền thao tác trên bài học này");
        }
        if (lesson.getChapter().getCourse().getStatus() == CourseStatus.PENDING || lesson.getChapter().getCourse().getStatus() == CourseStatus.PUBLISHED) {
            throw new BusinessRuleViolationException("Khóa học đang ở trạng thái không thể chỉnh sửa");
        }
        return lesson;
    }

    /**
     * BR-COURSE-06 — phục vụ kiểm duyệt: Admin xem trực tiếp video/tài liệu của MỌI bài học
     * (kể cả không Preview) trong lúc khóa học đang {@code PENDING}, không bị giới hạn bởi điều
     * kiện sở hữu ở BR-ENROLL-02 (BR đó chỉ áp dụng cho Học viên/Guest). Ngoài lúc chờ duyệt,
     * Admin không có quyền xem nội dung bài học qua đường này.
     */
    Lesson loadLessonForModeration(Long lessonId) {
        Lesson lesson = lessonRepository.findById(lessonId)
                .orElseThrow(() -> new ResourceNotFoundException("Lesson", lessonId));
        if (lesson.getChapter().getCourse().getStatus() != CourseStatus.PENDING) {
            throw new AccessDeniedDomainException(
                    "Chỉ được xem nội dung bài học của khóa học đang chờ duyệt (BR-COURSE-06)");
        }
        return lesson;
    }

    private Res mapToRes(Lesson lesson) {
        return new Res(
                lesson.getId(),
                lesson.getTitle(),
                lesson.getDisplayOrder(),
                lesson.getIsPreview(),
                lesson.getStatus(),
                lesson.getVideoSource(),
                lesson.getVideoUrl(),
                lesson.getYoutubeId(),
                lesson.getDurationSec(),
                lesson.getDescription(),
                lesson.getYoutubeLicense(),
                lesson.getYoutubeRightsConfirmedAt() != null
        );
    }
}
