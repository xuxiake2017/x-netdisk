package group.xuxiake.web;

import com.github.pagehelper.PageInfo;
import com.github.tobato.fastdfs.domain.proto.storage.DownloadCallback;
import com.github.tobato.fastdfs.domain.fdfs.StorePath;
import com.github.tobato.fastdfs.service.FastFileStorageClient;
import com.drew.lang.GeoLocation;
import com.drew.metadata.exif.ExifDirectoryBase;
import com.drew.metadata.exif.ExifSubIFDDirectory;
import group.xuxiake.common.entity.FileMedia;
import group.xuxiake.common.entity.FileOrigin;
import group.xuxiake.common.entity.FileShare;
import group.xuxiake.common.entity.Page;
import group.xuxiake.common.entity.Result;
import group.xuxiake.common.entity.UserFile;
import group.xuxiake.common.entity.User;
import group.xuxiake.common.entity.FileRecycle;
import group.xuxiake.common.entity.param.UserAppRegisteParam;
import group.xuxiake.common.entity.param.BatchMoveImageParam;
import group.xuxiake.common.entity.param.UserProfileUpdateParam;
import group.xuxiake.common.entity.wechat.LoginAndRegisterParam;
import group.xuxiake.common.entity.show.FileShowMedia;
import group.xuxiake.common.entity.show.AlbumShow;
import group.xuxiake.common.entity.show.TextPreviewInfo;
import group.xuxiake.common.enums.ClientType;
import group.xuxiake.common.mapper.FileMediaMapper;
import group.xuxiake.common.mapper.FileOriginMapper;
import group.xuxiake.common.mapper.FileRecycleMapper;
import group.xuxiake.common.mapper.FileShareMapper;
import group.xuxiake.common.mapper.UserFileMapper;
import group.xuxiake.common.mapper.UserMapper;
import group.xuxiake.common.mapper.StorageDeleteTaskMapper;
import group.xuxiake.common.util.RecyclePurgeHelper;
import group.xuxiake.common.util.FileUtil;
import group.xuxiake.common.util.NicknameGenerator;
import group.xuxiake.common.util.NetdiskConstant;
import group.xuxiake.common.util.NetdiskErrMsgConstant;
import group.xuxiake.common.util.RedisUtils;
import group.xuxiake.web.configuration.AppConfiguration;
import group.xuxiake.web.configuration.CustomConfiguration;
import group.xuxiake.web.util.ConvertVideoUtil;
import group.xuxiake.web.util.EmailAddressUtil;
import group.xuxiake.web.util.FastDFSClientWrapper;
import group.xuxiake.web.util.FileDownloadUtil;
import group.xuxiake.web.util.ImageUtil;
import group.xuxiake.web.util.PasswordEncoder;
import group.xuxiake.web.aspect.SysLogRecord;
import group.xuxiake.web.service.impl.UserServiceImpl;
import group.xuxiake.web.service.impl.WeChatServiceImpl;
import group.xuxiake.web.service.impl.FileServiceImpl;
import group.xuxiake.web.service.impl.ImageServiceImpl;
import group.xuxiake.web.service.impl.ShareFileServiceImpl;
import group.xuxiake.web.service.impl.RecycleServiceImpl;
import group.xuxiake.web.service.impl.StorageRollbackCleanupService;
import org.apache.shiro.crypto.hash.SimpleHash;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.servlet.http.HttpServletRequest;
import javax.imageio.ImageIO;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class XNetdiskWebApplicationTests {

    @Test
    @SuppressWarnings("unchecked")
    void shouldBuildAlbumsFromTheExistingFolderTree() {
        ImageServiceImpl service = new ImageServiceImpl();
        UserFileMapper userFileMapper = mock(UserFileMapper.class);
        ReflectionTestUtils.setField(service, "userFileMapper", userFileMapper);
        ReflectionTestUtils.setField(service, "appConfiguration", new AppConfiguration());

        UserFile travel = directory(10, -1, "旅行");
        UserFile beijing = directory(11, 10, "北京");
        UserFile empty = directory(12, -1, "空相册");
        List<FileShowMedia> images = new ArrayList<>();
        for (int index = 1; index <= 5; index++) {
            FileShowMedia image = imageWithShootTime(new Date());
            image.setParentId(11);
            FileOrigin origin = new FileOrigin();
            if (index == 1) {
                origin.setFileType(NetdiskConstant.FILE_TYPE_OF_VIDEO);
                FileMedia media = image.getFileMedia();
                media.setThumbnailUrl("http://files/video-cover.jpg");
            } else {
                origin.setFileType(NetdiskConstant.FILE_TYPE_OF_PIC);
                origin.setPreviewUrl("http://files/cover-" + index + ".jpg");
            }
            image.setFileOrigin(origin);
            images.add(image);
        }
        when(userFileMapper.findAllNormalDirectories(7)).thenReturn(Arrays.asList(travel, beijing, empty));
        when(userFileMapper.findAllImg(7)).thenReturn(images);

        User principal = new User();
        principal.setId(7);
        Subject subject = mock(Subject.class);
        when(subject.getPrincipal()).thenReturn(principal);
        Page page = new Page();
        page.setParentId(-1);

        ThreadContext.bind(subject);
        try {
            Result result = service.listAlbums(page);
            PageInfo<AlbumShow> pageInfo = (PageInfo<AlbumShow>) result.getData();

            assertEquals(1, pageInfo.getTotal());
            AlbumShow beijingAlbum = pageInfo.getList().get(0);
            assertEquals("旅行 / 北京", beijingAlbum.getPathName());
            assertEquals(5, beijingAlbum.getDirectImageCount());
            assertEquals(Arrays.asList(
                    "http://files/video-cover.jpg",
                    "http://files/cover-2.jpg",
                    "http://files/cover-3.jpg",
                    "http://files/cover-4.jpg"), beijingAlbum.getCoverUrls());

            page.setParentId(10);
            Result parentDetail = service.albumDetail(page);
            Map<String, Object> parentData = (Map<String, Object>) parentDetail.getData();
            assertEquals(0, ((PageInfo<?>) parentData.get("images")).getTotal());

            page.setParentId(11);
            Result childDetail = service.albumDetail(page);
            Map<String, Object> childData = (Map<String, Object>) childDetail.getData();
            assertEquals(5, ((PageInfo<?>) childData.get("images")).getTotal());
            assertFalse(((List<?>) childData.get("list")).isEmpty());
        } finally {
            ThreadContext.unbindSubject();
        }
    }

    private UserFile directory(int id, int parentId, String name) {
        UserFile directory = new UserFile();
        directory.setId(id);
        directory.setParentId(parentId);
        directory.setFileName(name);
        return directory;
    }

    @Test
    void shouldGroupImagesByCalendarDay() {
        ImageServiceImpl service = new ImageServiceImpl();
        Calendar calendar = Calendar.getInstance();
        calendar.set(2026, Calendar.DECEMBER, 2, 1, 0, 0);
        calendar.set(Calendar.MILLISECOND, 0);
        FileShowMedia decemberSecond = imageWithShootTime(calendar.getTime());
        calendar.set(2026, Calendar.DECEMBER, 1, 23, 0, 0);
        FileShowMedia decemberFirstNight = imageWithShootTime(calendar.getTime());
        calendar.set(2026, Calendar.DECEMBER, 1, 1, 0, 0);
        FileShowMedia decemberFirstMorning = imageWithShootTime(calendar.getTime());

        PageInfo<FileShowMedia> pageInfo = new PageInfo<>(Arrays.asList(
                decemberSecond, decemberFirstNight, decemberFirstMorning));
        List<Map<Object, Object>> groups = service.sortImgByDay(pageInfo);

        assertEquals(2, groups.size());
        assertEquals(1, ((List<?>) groups.get(0).values().iterator().next()).size());
        assertEquals(2, ((List<?>) groups.get(1).values().iterator().next()).size());
        assertEquals(service.getDay(decemberSecond.getFileMedia().getShootTime()),
                groups.get(0).keySet().iterator().next());
    }

    @Test
    void shouldUseFileCreateTimeWhenHistoricalMediaHasNoShootTime() {
        ImageServiceImpl service = new ImageServiceImpl();
        Date createTime = new Date(1796169600000L);
        FileShowMedia historicalVideo = imageWithShootTime(null);
        historicalVideo.setCreateTime(createTime);

        PageInfo<FileShowMedia> pageInfo = new PageInfo<>(Arrays.asList(historicalVideo));
        List<Map<Object, Object>> groups = service.sortImgByDay(pageInfo);

        assertEquals(createTime, historicalVideo.getFileMedia().getShootTime());
        assertEquals(service.getDay(createTime), groups.get(0).keySet().iterator().next());
    }

    private FileShowMedia imageWithShootTime(Date shootTime) {
        FileMedia fileMedia = new FileMedia();
        fileMedia.setShootTime(shootTime);
        FileShowMedia image = new FileShowMedia();
        image.setFileMedia(fileMedia);
        return image;
    }

    @Test
    void shouldRejectAvatarUploadWhenTransactionAdviceIsMissing() {
        UserServiceImpl service = new UserServiceImpl();
        User principal = new User();
        principal.setId(10);
        Subject subject = mock(Subject.class);
        when(subject.getPrincipal()).thenReturn(principal);
        MockMultipartFile avatar = new MockMultipartFile(
                "file", "avatar.png", "image/png", new byte[]{1, 2, 3});

        ThreadContext.bind(subject);
        try {
            Result result = service.uploadAvatar(avatar);

            assertEquals(NetdiskErrMsgConstant.REQUEST_ERROR, result.getCode());
            assertEquals("头像上传服务暂不可用", result.getMsg());
        } finally {
            ThreadContext.unbindSubject();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldReturnUtf8TextPreviewWithoutBom() throws Exception {
        FileServiceImpl service = new FileServiceImpl();
        UserFileMapper userFileMapper = mock(UserFileMapper.class);
        FileOriginMapper fileOriginMapper = mock(FileOriginMapper.class);
        FastDFSClientWrapper fastDFSClientWrapper = mock(FastDFSClientWrapper.class);
        CustomConfiguration customConfiguration = new CustomConfiguration();
        customConfiguration.setTextPreviewSizeMax(2L * 1024 * 1024);
        AppConfiguration appConfiguration = new AppConfiguration();
        appConfiguration.setCustomConfiguration(customConfiguration);
        ReflectionTestUtils.setField(service, "userFileMapper", userFileMapper);
        ReflectionTestUtils.setField(service, "fileOriginMapper", fileOriginMapper);
        ReflectionTestUtils.setField(service, "fastDFSClientWrapper", fastDFSClientWrapper);
        ReflectionTestUtils.setField(service, "appConfiguration", appConfiguration);

        User principal = new User();
        principal.setId(10);
        Subject subject = mock(Subject.class);
        when(subject.getPrincipal()).thenReturn(principal);
        UserFile userFile = new UserFile();
        userFile.setId(20);
        userFile.setUserId(10);
        userFile.setFileName("说明.txt");
        FileOrigin origin = new FileOrigin();
        origin.setFilePath("group1/M00/readme.txt");
        origin.setFileExtName("txt");
        byte[] content = "文本预览".getBytes(StandardCharsets.UTF_8);
        byte[] stored = new byte[content.length + 3];
        stored[0] = (byte) 0xEF;
        stored[1] = (byte) 0xBB;
        stored[2] = (byte) 0xBF;
        System.arraycopy(content, 0, stored, 3, content.length);
        origin.setFileSize((long) stored.length);
        when(userFileMapper.findFileByKey("text-key")).thenReturn(userFile);
        when(fileOriginMapper.findByUserFileId(20)).thenReturn(origin);
        when(fastDFSClientWrapper.downloadFile(eq(origin.getFilePath()), any(DownloadCallback.class)))
                .thenAnswer(invocation -> {
                    DownloadCallback<byte[]> callback = invocation.getArgument(1);
                    return callback.recv(new ByteArrayInputStream(stored));
                });

        ThreadContext.bind(subject);
        try {
            Result result = service.previewText("text-key");

            assertEquals(NetdiskErrMsgConstant.REQUEST_SUCCESS, result.getCode());
            TextPreviewInfo preview = (TextPreviewInfo) result.getData();
            assertEquals("UTF-8_BOM", preview.getEncoding());
            assertEquals("文本预览", preview.getContent());
        } finally {
            ThreadContext.unbindSubject();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldBatchDeleteDistinctOwnedFilesAndUpdateCapacityOnce() {
        FileServiceImpl service = new FileServiceImpl();
        UserFileMapper userFileMapper = mock(UserFileMapper.class);
        UserMapper userMapper = mock(UserMapper.class);
        FileRecycleMapper fileRecycleMapper = mock(FileRecycleMapper.class);
        AppConfiguration appConfiguration = new AppConfiguration();
        CustomConfiguration customConfiguration = new CustomConfiguration();
        customConfiguration.setRecycleDelayTime(3600000L);
        appConfiguration.setCustomConfiguration(customConfiguration);
        ReflectionTestUtils.setField(service, "userFileMapper", userFileMapper);
        ReflectionTestUtils.setField(service, "userMapper", userMapper);
        ReflectionTestUtils.setField(service, "fileRecycleMapper", fileRecycleMapper);
        ReflectionTestUtils.setField(service, "appConfiguration", appConfiguration);

        User user = new User();
        user.setId(7);
        UserFile first = normalFile(11, 7, "first-key");
        UserFile second = normalFile(12, 7, "second-key");
        when(userMapper.selectByPrimaryKeyForUpdate(7)).thenReturn(user);
        when(userFileMapper.findOwnedFileByKeyForUpdate("first-key", 7)).thenReturn(first);
        when(userFileMapper.findOwnedFileByKeyForUpdate("second-key", 7)).thenReturn(second);
        when(userFileMapper.deleteFile(anyString())).thenReturn(1);
        when(userFileMapper.countNormalFilesWithoutOrigin(7)).thenReturn(0);
        when(userFileMapper.sumNormalFileSizeByUserId(7)).thenReturn(0L);
        when(userMapper.updateByPrimaryKeySelective(user)).thenReturn(1);
        final int[] recycleId = {100};
        when(fileRecycleMapper.insertSelective(any(FileRecycle.class))).thenAnswer(invocation -> {
            FileRecycle recycle = invocation.getArgument(0);
            recycle.setRecycleId(recycleId[0]++);
            return 1;
        });

        User principal = new User();
        principal.setId(7);
        Subject subject = mock(Subject.class);
        when(subject.getPrincipal()).thenReturn(principal);
        ThreadContext.bind(subject);
        TransactionSynchronizationManager.initSynchronization();
        try {
            Result result = service.batchDeleteFiles(Arrays.asList(
                    "first-key", "second-key", "first-key"));

            assertEquals(NetdiskErrMsgConstant.REQUEST_SUCCESS, result.getCode());
            assertEquals(2, ((Map<String, Object>) result.getData()).get("deletedCount"));
            verify(userFileMapper).deleteFile("first-key");
            verify(userFileMapper).deleteFile("second-key");
            verify(fileRecycleMapper, times(2)).insertSelective(any(FileRecycle.class));
            verify(userMapper).updateByPrimaryKeySelective(user);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            ThreadContext.unbindSubject();
        }
    }

    private UserFile normalFile(int id, int userId, String key) {
        UserFile userFile = new UserFile();
        userFile.setId(id);
        userFile.setUserId(userId);
        userFile.setKey(key);
        userFile.setIsDir(NetdiskConstant.FILE_IS_NOT_DIR);
        return userFile;
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldBatchMoveImagesFromDifferentFoldersAndSkipTargetAlbumFiles() {
        FileServiceImpl service = new FileServiceImpl();
        UserFileMapper userFileMapper = mock(UserFileMapper.class);
        FileOriginMapper fileOriginMapper = mock(FileOriginMapper.class);
        ReflectionTestUtils.setField(service, "userFileMapper", userFileMapper);
        ReflectionTestUtils.setField(service, "fileOriginMapper", fileOriginMapper);

        UserFile first = normalFile(11, 7, "first-key");
        first.setParentId(10);
        UserFile second = normalFile(12, 7, "second-key");
        second.setParentId(20);
        UserFile targetAlbum = directory(20, -1, "目标相册");
        targetAlbum.setUserId(7);
        targetAlbum.setIsDir(NetdiskConstant.FILE_IS_DIR);
        FileOrigin firstOrigin = new FileOrigin();
        firstOrigin.setFileType(NetdiskConstant.FILE_TYPE_OF_PIC);
        FileOrigin secondOrigin = new FileOrigin();
        secondOrigin.setFileType(NetdiskConstant.FILE_TYPE_OF_VIDEO);

        when(userFileMapper.findOwnedFileByKeyForUpdate("first-key", 7)).thenReturn(first);
        when(userFileMapper.findOwnedFileByKeyForUpdate("second-key", 7)).thenReturn(second);
        when(userFileMapper.findOwnedDirectoryByIdForUpdate(20, 7)).thenReturn(targetAlbum);
        when(fileOriginMapper.findByUserFileId(11)).thenReturn(firstOrigin);
        when(fileOriginMapper.findByUserFileId(12)).thenReturn(secondOrigin);
        when(userFileMapper.updateByPrimaryKeySelective(any(UserFile.class))).thenReturn(1);

        BatchMoveImageParam param = new BatchMoveImageParam();
        param.setFileKeys(Arrays.asList("first-key", "second-key", "first-key"));
        param.setTargetParentId(20);
        User principal = new User();
        principal.setId(7);
        Subject subject = mock(Subject.class);
        when(subject.getPrincipal()).thenReturn(principal);

        ThreadContext.bind(subject);
        try {
            Result result = service.batchMoveImages(param);
            Map<String, Object> data = (Map<String, Object>) result.getData();

            assertEquals(NetdiskErrMsgConstant.REQUEST_SUCCESS, result.getCode());
            assertEquals(1, data.get("movedCount"));
            assertEquals(1, data.get("skippedCount"));
            assertEquals(Arrays.asList(10), data.get("sourceParentIds"));
            verify(userFileMapper).updateByPrimaryKeySelective(argThat(file ->
                    Integer.valueOf(11).equals(file.getId())
                            && Integer.valueOf(20).equals(file.getParentId())));
            verify(userFileMapper, times(1)).updateByPrimaryKeySelective(any(UserFile.class));
        } finally {
            ThreadContext.unbindSubject();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldCreateAlbumAndMoveImagesInTheSameBatchOperation() {
        FileServiceImpl service = new FileServiceImpl();
        UserFileMapper userFileMapper = mock(UserFileMapper.class);
        FileOriginMapper fileOriginMapper = mock(FileOriginMapper.class);
        ReflectionTestUtils.setField(service, "userFileMapper", userFileMapper);
        ReflectionTestUtils.setField(service, "fileOriginMapper", fileOriginMapper);

        UserFile image = normalFile(11, 7, "image-key");
        image.setParentId(10);
        FileOrigin origin = new FileOrigin();
        origin.setFileType(NetdiskConstant.FILE_TYPE_OF_PIC);
        when(userFileMapper.findOwnedFileByKeyForUpdate("image-key", 7)).thenReturn(image);
        when(fileOriginMapper.findByUserFileId(11)).thenReturn(origin);
        when(userFileMapper.insertSelective(any(UserFile.class))).thenAnswer(invocation -> {
            UserFile album = invocation.getArgument(0);
            album.setId(30);
            return 1;
        });
        when(userFileMapper.updateByPrimaryKeySelective(any(UserFile.class))).thenReturn(1);

        BatchMoveImageParam param = new BatchMoveImageParam();
        param.setFileKeys(Arrays.asList("image-key"));
        param.setNewAlbumName("新相册");
        User principal = new User();
        principal.setId(7);
        Subject subject = mock(Subject.class);
        when(subject.getPrincipal()).thenReturn(principal);

        ThreadContext.bind(subject);
        try {
            Result result = service.batchMoveImages(param);
            Map<String, Object> data = (Map<String, Object>) result.getData();

            assertEquals(NetdiskErrMsgConstant.REQUEST_SUCCESS, result.getCode());
            assertEquals(30, data.get("targetParentId"));
            assertEquals(true, data.get("albumCreated"));
            assertEquals(1, data.get("movedCount"));
            verify(userFileMapper).updateByPrimaryKeySelective(argThat(file ->
                    Integer.valueOf(11).equals(file.getId())
                            && Integer.valueOf(30).equals(file.getParentId())));
        } finally {
            ThreadContext.unbindSubject();
        }
    }

    @Test
    void shouldClassifyAdditionalPreviewFormats() {
        assertFileType(NetdiskConstant.FILE_TYPE_OF_WORD, "odt", "rtf");
        assertFileType(NetdiskConstant.FILE_TYPE_OF_EXCEL, "ods", "csv");
        assertFileType(NetdiskConstant.FILE_TYPE_OF_POWERPOINT, "odp");
        assertFileType(NetdiskConstant.FILE_TYPE_OF_PIC, "gif", "bmp");
        assertFileType(NetdiskConstant.FILE_TYPE_OF_MUSIC,
                "flac", "ape", "wav", "aac", "m4a", "ogg", "opus");
        assertFileType(NetdiskConstant.FILE_TYPE_OF_VIDEO,
                "mov", "webm", "wmv", "mpg", "mpeg", "m4v", "3gp");
        assertEquals(NetdiskConstant.FILE_TYPE_OF_VIDEO, FileUtil.getFileType("MOV"));
    }

    @Test
    void shouldCreateSeparateJpegPreviewAndThumbnail() throws Exception {
        BufferedImage source = new BufferedImage(2400, 1200, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = source.createGraphics();
        try {
            graphics.setColor(new Color(255, 0, 0, 128));
            graphics.fillRect(0, 0, source.getWidth(), source.getHeight());
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream sourceOutput = new ByteArrayOutputStream();
        ImageIO.write(source, "png", sourceOutput);

        ImageUtil.ImageVariants variants = ImageUtil.createJpegVariants(
                new ByteArrayInputStream(sourceOutput.toByteArray()), 1920, 0.82D, 400, 0.78D);
        BufferedImage preview = ImageIO.read(new ByteArrayInputStream(variants.getPreview()));
        BufferedImage thumbnail = ImageIO.read(new ByteArrayInputStream(variants.getThumbnail()));

        assertEquals(1920, preview.getWidth());
        assertEquals(960, preview.getHeight());
        assertEquals(400, thumbnail.getWidth());
        assertEquals(200, thumbnail.getHeight());
        assertFalse(preview.getColorModel().hasAlpha());
        assertFalse(thumbnail.getColorModel().hasAlpha());
    }

    @Test
    void shouldPreferExifDateTimeOriginalAsShootTime() {
        Date dateTimeOriginal = new Date(1000L);
        Date dateTime = new Date(2000L);
        Date fileModifiedTime = new Date(3000L);

        Date shootTime = ReflectionTestUtils.invokeMethod(ImageUtil.class, "selectShootTime",
                dateTimeOriginal, dateTime, fileModifiedTime, 4000L);

        assertEquals(dateTimeOriginal, shootTime);
    }

    @Test
    void shouldParseExifShootTimeWithItsUtcOffset() {
        ExifSubIFDDirectory directory = new ExifSubIFDDirectory();
        directory.setString(ExifDirectoryBase.TAG_DATETIME_ORIGINAL, "2026:12:13 18:03:03");
        directory.setString(ExifDirectoryBase.TAG_TIME_ZONE_ORIGINAL, "+08:00");

        Date shootTime = ReflectionTestUtils.invokeMethod(ImageUtil.class, "getExifDate",
                directory, ExifDirectoryBase.TAG_DATETIME_ORIGINAL,
                directory, ExifDirectoryBase.TAG_TIME_ZONE_ORIGINAL);
        Calendar expected = Calendar.getInstance(TimeZone.getTimeZone("GMT+08:00"));
        expected.clear();
        expected.set(2026, Calendar.DECEMBER, 13, 18, 3, 3);

        assertEquals(expected.getTime(), shootTime);
    }

    @Test
    void shouldUseFixedChinaOffsetWhenExifHasNoUtcOffset() {
        ExifSubIFDDirectory directory = new ExifSubIFDDirectory();
        directory.setString(ExifDirectoryBase.TAG_DATETIME_ORIGINAL, "2026:12:13 18:03:03");

        Date shootTime = ReflectionTestUtils.invokeMethod(ImageUtil.class, "getExifDate",
                directory, ExifDirectoryBase.TAG_DATETIME_ORIGINAL,
                directory, ExifDirectoryBase.TAG_TIME_ZONE_ORIGINAL);
        Calendar expected = Calendar.getInstance(TimeZone.getTimeZone("GMT+08:00"));
        expected.clear();
        expected.set(2026, Calendar.DECEMBER, 13, 18, 3, 3);

        assertEquals(expected.getTime(), shootTime);
    }

    @Test
    void shouldFormatGpsCoordinatesForStorage() {
        String location = ReflectionTestUtils.invokeMethod(ImageUtil.class, "formatGpsLocation",
                new GeoLocation(39.9042D, 116.4074D));

        assertEquals("39.904200,116.407400", location);
    }

    private void assertFileType(int expectedType, String... extensions) {
        for (String extension : extensions) {
            assertEquals(expectedType, FileUtil.getFileType(extension), extension);
        }
    }

    @Test
    void shouldReportInvalidDirectoryNameSeparatelyFromEmptyName() {
        FileServiceImpl service = new FileServiceImpl();
        Subject subject = mock(Subject.class);
        ThreadContext.bind(subject);
        try {
            UserFile invalid = new UserFile();
            invalid.setFileName("111/");
            invalid.setParentId(-1);
            Result invalidResult = service.mkDir(invalid);
            assertEquals(NetdiskErrMsgConstant.MKDIR_NAME_INVALID, invalidResult.getCode());

            UserFile empty = new UserFile();
            empty.setFileName("  ");
            empty.setParentId(-1);
            Result emptyResult = service.mkDir(empty);
            assertEquals(NetdiskErrMsgConstant.MKDIR_NAME_IS_NULL, emptyResult.getCode());
        } finally {
            ThreadContext.unbindSubject();
        }
    }

    @Test
    void shouldCalculateMd5WhileUploadingToStorage() throws Exception {
        byte[] content = "netdisk-content".getBytes(StandardCharsets.UTF_8);
        FastFileStorageClient storageClient = mock(FastFileStorageClient.class);
        when(storageClient.uploadFile(any(InputStream.class), eq((long) content.length), eq("txt"), eq(null)))
                .thenAnswer(invocation -> {
                    InputStream inputStream = invocation.getArgument(0);
                    byte[] uploaded = new byte[content.length];
                    int offset = 0;
                    while (offset < uploaded.length) {
                        int count = inputStream.read(uploaded, offset, uploaded.length - offset);
                        if (count < 0) {
                            break;
                        }
                        offset += count;
                    }
                    assertTrue(Arrays.equals(content, uploaded));
                    return new StorePath("group1", "M00/test.txt");
                });
        FastDFSClientWrapper wrapper = new FastDFSClientWrapper();
        ReflectionTestUtils.setField(wrapper, "storageClient", storageClient);
        MockMultipartFile file = new MockMultipartFile("file", "test.txt", "text/plain", content);

        FastDFSClientWrapper.UploadResult uploadResult = wrapper.uploadFileWithMd5(file);

        assertEquals("group1/M00/test.txt", uploadResult.getFilePath());
        assertEquals("3adf6a71fee2da218e8ef1fffb16acb4", uploadResult.getMd5Hex());
    }

    @Test
    void shouldQueueStorageDeleteWhenRollbackCleanupFails() {
        FastDFSClientWrapper fastDFSClientWrapper = mock(FastDFSClientWrapper.class);
        StorageDeleteTaskMapper storageDeleteTaskMapper = mock(StorageDeleteTaskMapper.class);
        StorageRollbackCleanupService service = new StorageRollbackCleanupService();
        ReflectionTestUtils.setField(service, "fastDFSClientWrapper", fastDFSClientWrapper);
        ReflectionTestUtils.setField(service, "storageDeleteTaskMapper", storageDeleteTaskMapper);
        doThrow(new RuntimeException("storage unavailable"))
                .when(fastDFSClientWrapper).deleteFile("group1/M00/orphan.dat");

        service.deleteOrQueue("group1/M00/orphan.dat");

        verify(storageDeleteTaskMapper).insertIgnore("group1/M00/orphan.dat");
    }

    @Test
    void shouldValidateProfileFieldsAndPasswordStrength() {
        UserServiceImpl service = new UserServiceImpl();
        UserProfileUpdateParam valid = new UserProfileUpdateParam();
        valid.setNickName("快乐小熊0001");
        valid.setSex(1);
        assertTrue(((Boolean) ReflectionTestUtils.invokeMethod(service, "isValidProfile", valid)).booleanValue());

        UserProfileUpdateParam invalid = new UserProfileUpdateParam();
        invalid.setNickName("   ");
        assertFalse(((Boolean) ReflectionTestUtils.invokeMethod(service, "isValidProfile", invalid)).booleanValue());
        assertTrue(((Boolean) ReflectionTestUtils.invokeMethod(service, "isStrongPassword", "netdisk2026")).booleanValue());
        assertFalse(((Boolean) ReflectionTestUtils.invokeMethod(service, "isStrongPassword", "12345678")).booleanValue());
    }

    @Test
    void shouldRestoreToResourcesWhenOriginalParentWasPurged() {
        FileRecycleMapper recycleMapper = mock(FileRecycleMapper.class);
        UserFileMapper userFileMapper = mock(UserFileMapper.class);
        UserMapper userMapper = mock(UserMapper.class);
        FileOriginMapper fileOriginMapper = mock(FileOriginMapper.class);
        RecycleServiceImpl service = new RecycleServiceImpl();
        ReflectionTestUtils.setField(service, "recycleMapper", recycleMapper);
        ReflectionTestUtils.setField(service, "userFileMapper", userFileMapper);
        ReflectionTestUtils.setField(service, "userMapper", userMapper);
        ReflectionTestUtils.setField(service, "fileOriginMapper", fileOriginMapper);

        User principal = new User();
        principal.setId(10);
        principal.setUsedMemory(0L);
        principal.setTotalMemory(1024L);
        Subject subject = mock(Subject.class);
        when(subject.getPrincipal()).thenReturn(principal);

        UserFile recycledFile = new UserFile();
        recycledFile.setId(1);
        recycledFile.setKey("recycled-key");
        recycledFile.setUserId(10);
        recycledFile.setParentId(999);
        recycledFile.setIsDir(1);
        recycledFile.setStatus(1);
        FileRecycle recycle = new FileRecycle();
        recycle.setRecycleId(20);
        recycle.setFileId(1);
        recycle.setDeleteUserId(10);
        recycle.setRecycleStatus(0);
        recycle.setOverTime(new Date(System.currentTimeMillis() + 60000));
        UserFile resources = new UserFile();
        resources.setId(88);
        FileOrigin origin = new FileOrigin();
        origin.setFileSize(10L);

        when(userFileMapper.findFileBySaveNameForReback("recycled-key")).thenReturn(recycledFile);
        when(recycleMapper.selectByPrimaryKeyForUpdate(20)).thenReturn(recycle);
        when(userMapper.selectByPrimaryKeyForUpdate(10)).thenReturn(principal);
        when(userFileMapper.sumNormalFileSizeByUserId(10)).thenReturn(0L, 10L);
        when(userFileMapper.selectByPrimaryKey(999)).thenReturn(null);
        when(userFileMapper.findFileByRealName(any(UserFile.class))).thenReturn(resources);
        when(fileOriginMapper.findByUserFileId(1)).thenReturn(origin);

        ThreadContext.bind(subject);
        TransactionSynchronizationManager.initSynchronization();
        try {
            Result result = service.reback(20, "recycled-key");

            assertEquals(NetdiskErrMsgConstant.REQUEST_SUCCESS, result.getCode());
            assertEquals(88, recycledFile.getParentId());
            assertEquals(10L, principal.getUsedMemory());
            verify(recycleMapper).deleteByPrimaryKey(20);
            verify(userFileMapper).updateByKeySelective(recycledFile);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            ThreadContext.unbindSubject();
        }
    }

    @Test
    void shouldLockSharePasswordAfterTooManyFailures() {
        FileShareMapper shareMapper = mock(FileShareMapper.class);
        UserFileMapper userFileMapper = mock(UserFileMapper.class);
        RedisUtils redisUtils = mock(RedisUtils.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        CustomConfiguration custom = new CustomConfiguration();
        custom.setShareMaxPasswordAttempts(2);
        custom.setSharePasswordLockTime(600000L);
        AppConfiguration appConfiguration = new AppConfiguration();
        appConfiguration.setCustomConfiguration(custom);
        ShareFileServiceImpl service = new ShareFileServiceImpl();
        ReflectionTestUtils.setField(service, "fileShareMapper", shareMapper);
        ReflectionTestUtils.setField(service, "userFileMapper", userFileMapper);
        ReflectionTestUtils.setField(service, "redisUtils", redisUtils);
        ReflectionTestUtils.setField(service, "request", request);
        ReflectionTestUtils.setField(service, "appConfiguration", appConfiguration);

        FileShare share = new FileShare();
        share.setShareId("private");
        share.setSharePwd("ABCD");
        share.setShareUserId(10);
        share.setFileId(1);
        share.setIsPublic(0);
        UserFile root = new UserFile();
        root.setId(1);
        root.setUserId(10);
        root.setStatus(0);
        when(shareMapper.findByShareId("private")).thenReturn(share);
        when(userFileMapper.selectByPrimaryKey(1)).thenReturn(root);
        when(request.getRemoteAddr()).thenReturn("127.0.0.1");
        when(redisUtils.incr(anyString(), eq(1L))).thenReturn(1L, 2L);

        Result first = service.checkPwd("private", "wrong");
        Result second = service.checkPwd("private", "wrong");

        assertEquals(NetdiskErrMsgConstant.GET_SHARE_FILE_SHAREPWD_IS_WRONG, first.getCode());
        assertEquals(NetdiskErrMsgConstant.SHARE_PWD_ATTEMPTS_EXCEEDED, second.getCode());
        verify(redisUtils).expire(anyString(), eq(600L));
    }

    @Test
    void shouldRejectExpiredAndRecycledSharesAndAllowPublicShare() {
        FileShareMapper shareMapper = mock(FileShareMapper.class);
        UserFileMapper userFileMapper = mock(UserFileMapper.class);
        ShareFileServiceImpl service = new ShareFileServiceImpl();
        ReflectionTestUtils.setField(service, "fileShareMapper", shareMapper);
        ReflectionTestUtils.setField(service, "userFileMapper", userFileMapper);

        FileShare expired = new FileShare();
        expired.setFileId(1);
        expired.setShareUserId(10);
        expired.setOverTime(new Date(System.currentTimeMillis() - 1000));
        when(shareMapper.findByShareId("expired")).thenReturn(expired);

        FileShare recycled = new FileShare();
        recycled.setFileId(2);
        recycled.setShareUserId(10);
        UserFile recycledRoot = new UserFile();
        recycledRoot.setId(2);
        recycledRoot.setUserId(10);
        recycledRoot.setStatus(2);
        when(shareMapper.findByShareId("recycled")).thenReturn(recycled);
        when(userFileMapper.selectByPrimaryKey(2)).thenReturn(recycledRoot);

        FileShare publicShare = new FileShare();
        publicShare.setFileId(3);
        publicShare.setShareUserId(10);
        publicShare.setIsPublic(1);
        UserFile publicRoot = new UserFile();
        publicRoot.setId(3);
        publicRoot.setUserId(10);
        publicRoot.setStatus(0);
        when(shareMapper.findByShareId("public")).thenReturn(publicShare);
        when(userFileMapper.selectByPrimaryKey(3)).thenReturn(publicRoot);

        Result expiredResult = service.checkPwd("expired", null);
        Result recycledResult = service.checkPwd("recycled", null);
        Result publicResult = service.checkPwd("public", null);

        assertEquals(NetdiskErrMsgConstant.GET_SHARE_FILE_EXPIRED, expiredResult.getCode());
        assertEquals(NetdiskErrMsgConstant.GET_SHARE_FILE_SHAREID_NOT_EXIST, recycledResult.getCode());
        assertEquals(NetdiskErrMsgConstant.REQUEST_SUCCESS, publicResult.getCode());
    }

    @Test
    void shouldStreamDirectoryAsZip() throws Exception {
        UserFileMapper userFileMapper = mock(UserFileMapper.class);
        FileOriginMapper fileOriginMapper = mock(FileOriginMapper.class);
        FastDFSClientWrapper fastDFSClientWrapper = mock(FastDFSClientWrapper.class);
        FileDownloadUtil downloadUtil = new FileDownloadUtil();
        ReflectionTestUtils.setField(downloadUtil, "userFileMapper", userFileMapper);
        ReflectionTestUtils.setField(downloadUtil, "fileOriginMapper", fileOriginMapper);
        ReflectionTestUtils.setField(downloadUtil, "fastDFSClientWrapper", fastDFSClientWrapper);

        UserFile root = new UserFile();
        root.setId(1);
        root.setUserId(10);
        root.setFileName("资料");
        root.setIsDir(0);
        root.setStatus(0);
        UserFile child = new UserFile();
        child.setId(2);
        child.setUserId(10);
        child.setParentId(1);
        child.setFileName("说明.txt");
        child.setIsDir(1);
        child.setStatus(0);
        FileOrigin origin = new FileOrigin();
        origin.setFilePath("group1/M00/readme.txt");

        when(userFileMapper.findChildren(10, 1)).thenReturn(Arrays.asList(child));
        when(fileOriginMapper.findByUserFileId(2)).thenReturn(origin);
        doAnswer(invocation -> {
            OutputStream output = invocation.getArgument(1);
            output.write("zip-content".getBytes(StandardCharsets.UTF_8));
            return null;
        }).when(fastDFSClientWrapper).downloadFile(eq("group1/M00/readme.txt"), any(OutputStream.class));

        MockHttpServletResponse response = new MockHttpServletResponse();
        downloadUtil.download(root, response);

        String content = null;
        try (ZipInputStream zip = new ZipInputStream(
                new ByteArrayInputStream(response.getContentAsByteArray()), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if ("资料/说明.txt".equals(entry.getName())) {
                    ByteArrayOutputStream output = new ByteArrayOutputStream();
                    byte[] buffer = new byte[64];
                    int length;
                    while ((length = zip.read(buffer)) != -1) {
                        output.write(buffer, 0, length);
                    }
                    content = new String(output.toByteArray(), StandardCharsets.UTF_8);
                }
            }
        }

        assertEquals("application/zip", response.getContentType());
        assertEquals("zip-content", content);
    }

    @Test
    void shouldRecordRegistrationClientTypeForEachEndpoint() throws Exception {
        Method webRegister = UserServiceImpl.class.getMethod("register", UserAppRegisteParam.class);
        Method appRegister = UserServiceImpl.class.getMethod("registerApp", UserAppRegisteParam.class);

        assertEquals(ClientType.WEB, webRegister.getAnnotation(SysLogRecord.class).clientType());
        assertEquals(ClientType.H5, appRegister.getAnnotation(SysLogRecord.class).clientType());
    }

    @Test
    void shouldGenerateFriendlyDefaultNickname() {
        String nickname = NicknameGenerator.generate();

        assertTrue(nickname.matches("(快乐|阳光|可爱|聪明|勇敢|活泼|温柔|开心)"
                + "(小熊|小兔|小鹿|星星|月亮|鲸鱼|海豚|小猫)\\d{4}"));
    }

    @Test
    void shouldGenerateMatchingDefaultAvatarFromPublicServerHost() {
        String[] nouns = {"小熊", "小兔", "小鹿", "星星", "月亮", "鲸鱼", "海豚", "小猫"};
        String[] avatarFiles = {
                "avatar_bear.jpg", "avatar_rabbit.jpg", "avatar_deer.jpg", "avatar_star.jpg",
                "avatar_moon.jpg", "avatar_whale.jpg", "avatar_dolphin.jpg", "avatar_cat.jpg"
        };

        for (int sample = 0; sample < 100; sample++) {
            NicknameGenerator.GeneratedProfile profile =
                    NicknameGenerator.generateProfile("https://example.com/", "netdisk/");
            boolean matched = false;
            for (int index = 0; index < nouns.length; index++) {
                if (profile.getNickname().contains(nouns[index])) {
                    assertEquals("https://example.com/netdisk/assets/default-avatars/" + avatarFiles[index],
                            profile.getAvatarUrl());
                    matched = true;
                    break;
                }
            }
            assertTrue(matched);
        }
    }

    @Test
    void shouldPackageAllDefaultAvatarResources() {
        String[] avatarFiles = {
                "avatar_bear.jpg", "avatar_rabbit.jpg", "avatar_deer.jpg", "avatar_star.jpg",
                "avatar_moon.jpg", "avatar_whale.jpg", "avatar_dolphin.jpg", "avatar_cat.jpg"
        };

        for (String avatarFile : avatarFiles) {
            assertNotNull(getClass().getResource(
                    "/static/assets/default-avatars/" + avatarFile));
        }
    }

    @Test
    void shouldNotDuplicateContextPathAlreadyIncludedInPublicServerHost() {
        NicknameGenerator.GeneratedProfile profile =
                NicknameGenerator.generateProfile("https://example.com/netdisk/", "/netdisk");

        assertTrue(profile.getAvatarUrl().startsWith(
                "https://example.com/netdisk/assets/default-avatars/avatar_"));
    }

    @Test
    void shouldCreateMiniAppUserWithoutWechatProfileAuthorization() {
        WeChatServiceImpl service = new WeChatServiceImpl();
        AppConfiguration appConfiguration = new AppConfiguration();
        CustomConfiguration customConfiguration = new CustomConfiguration();
        customConfiguration.setTotalMemory(104857600L);
        customConfiguration.setContextPath("/netdisk");
        customConfiguration.setServerHost("https://example.com/");
        appConfiguration.setCustomConfiguration(customConfiguration);
        ReflectionTestUtils.setField(service, "appConfiguration", appConfiguration);

        User user = ReflectionTestUtils.invokeMethod(service, "createMiniAppUser",
                "13800138000", null);

        assertTrue(user.getAvatar().startsWith(
                "https://example.com/netdisk/assets/default-avatars/avatar_"));
        assertEquals(0, user.getSex());
        assertEquals(104857600L, user.getTotalMemory());
        assertTrue(user.getNickName().matches("(快乐|阳光|可爱|聪明|勇敢|活泼|温柔|开心)"
                + "(小熊|小兔|小鹿|星星|月亮|鲸鱼|海豚|小猫)\\d{4}"));
    }

    @Test
    void shouldIssueCaptchaTicketBoundToPhone() {
        WeChatServiceImpl service = new WeChatServiceImpl();
        RedisUtils redisUtils = mock(RedisUtils.class);
        AppConfiguration appConfiguration = new AppConfiguration();
        appConfiguration.setCaptchaPrefix("CAPTCHA:");
        appConfiguration.setCaptchaTimeout(300000L);
        ReflectionTestUtils.setField(service, "redisUtils", redisUtils);
        ReflectionTestUtils.setField(service, "appConfiguration", appConfiguration);

        when(redisUtils.get("CAPTCHA:image-id")).thenReturn("Ab12");
        when(redisUtils.compareAndDelete("CAPTCHA:image-id", "Ab12")).thenReturn(true);
        when(redisUtils.set(argThat((String key) -> key.startsWith("MINIAPP_CAPTCHA_TICKET:")),
                eq("13800138000"), eq(300000L))).thenReturn(true);

        Result result = service.verifyCaptcha("image-id", "aB12", "13800138000");

        assertTrue(result.getData() instanceof String);
        assertFalse(((String) result.getData()).isEmpty());
        verify(redisUtils).compareAndDelete("CAPTCHA:image-id", "Ab12");
        verify(redisUtils).set(argThat((String key) -> key.startsWith("MINIAPP_CAPTCHA_TICKET:")),
                eq("13800138000"), eq(300000L));
    }

    @Test
    void shouldRejectSmsCodeIssuedForAnotherPhone() {
        WeChatServiceImpl service = new WeChatServiceImpl();
        RedisUtils redisUtils = mock(RedisUtils.class);
        CustomConfiguration customConfiguration = new CustomConfiguration();
        customConfiguration.setSmsMaxVerifyAttempts(5);
        customConfiguration.setTemplateCode("SMS:");
        customConfiguration.setVerifySmsExpire(300000);
        ReflectionTestUtils.setField(service, "redisUtils", redisUtils);
        ReflectionTestUtils.setField(service, "customConfiguration", customConfiguration);

        LoginAndRegisterParam param = new LoginAndRegisterParam();
        param.setCode("wx-code");
        param.setPhone("13900139000");
        param.setUuid("sms-id");
        param.setSmsCaptcha("1234");
        when(redisUtils.get("SMS:sms-id")).thenReturn("13800138000:1234");
        when(redisUtils.incr("MINIAPP_SMS_ATTEMPTS:sms-id", 1L)).thenReturn(1L);

        Result result = service.loginAndRegister(param);

        assertEquals(NetdiskErrMsgConstant.REQUEST_ERROR, result.getCode());
        assertEquals("短信验证码错误", result.getMsg());
        verify(redisUtils).expire("MINIAPP_SMS_ATTEMPTS:sms-id", 300L);
        verify(redisUtils, never()).compareAndDelete("SMS:sms-id", "13900139000:1234");
    }

    @Test
    void shouldNormalizeAndValidateRegistrationEmail() {
        String email = EmailAddressUtil.normalize("  User.Name+tag@Example.COM  ");

        assertEquals("user.name+tag@example.com", email);
        assertTrue(EmailAddressUtil.isValid(email));
        assertFalse(EmailAddressUtil.isValid("invalid-email"));
        assertFalse(EmailAddressUtil.isValid("user@localhost"));
    }

    @Test
    void shouldParseFfprobeVideoInfo() {
        FileMedia fileMedia = new FileMedia();

        ReflectionTestUtils.invokeMethod(ConvertVideoUtil.class, "applyVideoInfo",
                "width=1920\nheight=1080\nduration=12.345000\n"
                        + "TAG:creation_time=2026-11-30T03:34:12.000000Z\n",
                fileMedia, 1L);

        assertEquals(1920, fileMedia.getVideoWidth());
        assertEquals(1080, fileMedia.getVideoHeight());
        assertEquals(12345, fileMedia.getVideoDuration());
        assertEquals(Date.from(java.time.Instant.parse("2026-11-30T03:34:12Z")), fileMedia.getShootTime());
    }

    @Test
    void shouldParseVideoIso6709Location() {
        FileMedia fileMedia = new FileMedia();

        ReflectionTestUtils.invokeMethod(ConvertVideoUtil.class, "applyVideoInfo",
                "width=1920\nheight=1080\nduration=12.345000\n"
                        + "TAG:com.apple.quicktime.location.ISO6709=+39.9042+116.4074+004.000/\n",
                fileMedia, 1L);

        assertEquals("39.904200,116.407400", fileMedia.getGpsLocation());
    }

    @Test
    void shouldUseLastModifiedTimeWhenVideoHasNoShootTime() {
        FileMedia fileMedia = new FileMedia();
        long lastModifiedDate = 1795996800000L;

        ReflectionTestUtils.invokeMethod(ConvertVideoUtil.class, "applyVideoInfo",
                "width=1280\nheight=720\nduration=2.000000\n", fileMedia, lastModifiedDate);

        assertEquals(new Date(lastModifiedDate), fileMedia.getShootTime());
    }

    @Test
    void shouldParseQuickTimeShootTimeWithoutOffsetColon() {
        FileMedia fileMedia = new FileMedia();

        ReflectionTestUtils.invokeMethod(ConvertVideoUtil.class, "applyVideoInfo",
                "width=720\nheight=1280\nduration=3.000000\n"
                        + "TAG:com.apple.quicktime.creationdate=2026-11-30T11:34:12+0800\n",
                fileMedia, 1L);

        assertEquals(Date.from(java.time.Instant.parse("2026-11-30T03:34:12Z")), fileMedia.getShootTime());
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldUseMobileCompatibleVideoEncodingOptions() {
        List<String> command = (List<String>) ReflectionTestUtils.invokeMethod(ConvertVideoUtil.class,
                "buildVideoConvertCommand", (Object) new String[]{"source.mov", "converted.mp4", "preview.mp4"});

        assertTrue(command.contains("libx264"));
        assertTrue(command.contains("yuv420p"));
        assertTrue(command.contains("main"));
        assertTrue(command.contains("4.1"));
        assertTrue(command.contains("aac"));
        assertTrue(command.contains("128k"));
        assertTrue(command.contains("44100"));
        assertTrue(command.stream().anyMatch(option -> option.contains("force_divisible_by=2")
                && option.contains("fps=30")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldLimitVideoThumbnailLongestEdgeTo400Pixels() {
        List<String> command = (List<String>) ReflectionTestUtils.invokeMethod(ConvertVideoUtil.class,
                "buildVideoThumbnailCommand", "source.mp4", "thumbnail.jpg", 5000L);

        assertTrue(command.stream().anyMatch(option -> option.contains("min(400,iw)")
                && option.contains("min(400,ih)")
                && option.contains("force_original_aspect_ratio=decrease")
                && option.contains("force_divisible_by=2")));
        assertTrue(command.contains("-q:v"));
        assertTrue(command.contains("4"));
    }

    @Test
    void shouldConsumeRemainingFastDfsDownloadContentWhenCallbackReturnsEarly() throws Exception {
        FastFileStorageClient storageClient = mock(FastFileStorageClient.class);
        FastDFSClientWrapper wrapper = new FastDFSClientWrapper();
        ReflectionTestUtils.setField(wrapper, "storageClient", storageClient);
        AtomicReference<ByteArrayInputStream> responseStream = new AtomicReference<>();

        when(storageClient.downloadFile(eq("group1"), eq("M00/test.jpg"), any()))
                .thenAnswer(invocation -> {
                    ByteArrayInputStream inputStream = new ByteArrayInputStream(
                            "image-content".getBytes(StandardCharsets.UTF_8));
                    responseStream.set(inputStream);
                    DownloadCallback<?> callback = invocation.getArgument(2);
                    return callback.recv(inputStream);
                });

        String result = wrapper.downloadFile("group1/M00/test.jpg", inputStream -> {
            byte[] header = new byte[5];
            assertEquals(5, inputStream.read(header));
            return new String(header, StandardCharsets.UTF_8);
        });

        assertEquals("image", result);
        assertEquals(0, responseStream.get().available());
    }

    @Test
    void shouldVerifyNewBcryptPassword() {
        String encoded = PasswordEncoder.encode("correct-password", "alice");

        assertTrue(encoded.startsWith("$2"));
        assertTrue(PasswordEncoder.isPasswordValid("correct-password", encoded, "alice"));
        assertFalse(PasswordEncoder.isPasswordValid("wrong-password", encoded, "alice"));
        assertFalse(PasswordEncoder.needsUpgrade(encoded));
    }

    @Test
    void shouldKeepLegacyPasswordCompatibleUntilLoginUpgrade() {
        String encoded = new SimpleHash("MD5", "legacy-password", "alice", 1024).toString();

        assertTrue(PasswordEncoder.isPasswordValid("legacy-password", encoded, "alice"));
        assertFalse(PasswordEncoder.isPasswordValid("wrong-password", encoded, "alice"));
        assertTrue(PasswordEncoder.needsUpgrade(encoded));
    }

    @Test
    void shouldPurgeOnlyOriginsWithoutOtherFileReferences() {
        UserFileMapper userFileMapper = mock(UserFileMapper.class);
        FileShareMapper fileShareMapper = mock(FileShareMapper.class);
        FileMediaMapper fileMediaMapper = mock(FileMediaMapper.class);
        FileOriginMapper fileOriginMapper = mock(FileOriginMapper.class);
        FileRecycleMapper fileRecycleMapper = mock(FileRecycleMapper.class);
        StorageDeleteTaskMapper storageDeleteTaskMapper = mock(StorageDeleteTaskMapper.class);

        UserFile exclusiveFile = new UserFile();
        exclusiveFile.setOriginId(10);
        UserFile sharedFile = new UserFile();
        sharedFile.setOriginId(20);
        List<Integer> fileIds = Arrays.asList(1, 2);
        when(userFileMapper.findRecycleChildIds(1)).thenReturn(fileIds);
        when(userFileMapper.findByIds(fileIds)).thenReturn(Arrays.asList(exclusiveFile, sharedFile));
        when(userFileMapper.countByOriginId(10)).thenReturn(0);
        when(userFileMapper.countByOriginId(20)).thenReturn(1);

        FileOrigin origin = new FileOrigin();
        origin.setFilePath("group1/M00/original.dat");
        origin.setPreviewUrl("https://files.example.com/group1/M00/preview.pdf");
        when(fileOriginMapper.selectByPrimaryKey(10)).thenReturn(origin);
        FileMedia media = new FileMedia();
        media.setThumbnailUrl("https://files.example.com/group1/M00/thumb.jpg");
        when(fileMediaMapper.findByOriginId(10)).thenReturn(media);

        List<String> paths = RecyclePurgeHelper.purge(100, 1, userFileMapper, fileShareMapper,
                fileMediaMapper, fileOriginMapper, fileRecycleMapper, storageDeleteTaskMapper);

        assertEquals(3, paths.size());
        assertTrue(paths.contains("group1/M00/original.dat"));
        assertTrue(paths.contains("group1/M00/preview.pdf"));
        assertTrue(paths.contains("group1/M00/thumb.jpg"));
        verify(fileOriginMapper).deleteByPrimaryKey(10);
        verify(fileOriginMapper, never()).deleteByPrimaryKey(20);
        verify(fileOriginMapper).selectByPrimaryKeyForUpdate(10);
        verify(fileOriginMapper).selectByPrimaryKeyForUpdate(20);
        verify(storageDeleteTaskMapper).insertIgnore("group1/M00/original.dat");
        verify(storageDeleteTaskMapper).insertIgnore("group1/M00/preview.pdf");
        verify(storageDeleteTaskMapper).insertIgnore("group1/M00/thumb.jpg");
        verify(userFileMapper).deleteByIds(fileIds);
        verify(fileRecycleMapper).deleteByPrimaryKey(100);
    }

}
