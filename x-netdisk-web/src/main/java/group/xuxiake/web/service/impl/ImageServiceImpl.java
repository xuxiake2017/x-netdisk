package group.xuxiake.web.service.impl;

import com.github.pagehelper.PageHelper;
import com.github.pagehelper.PageInfo;
import group.xuxiake.common.entity.User;
import group.xuxiake.common.entity.UserFile;
import group.xuxiake.common.entity.FileMedia;
import group.xuxiake.common.entity.show.AlbumPathItem;
import group.xuxiake.common.entity.show.AlbumShow;
import group.xuxiake.common.entity.show.FileShowMedia;
import group.xuxiake.common.mapper.UserFileMapper;
import group.xuxiake.common.util.NetdiskConstant;
import group.xuxiake.common.util.NetdiskErrMsgConstant;
import group.xuxiake.web.configuration.AppConfiguration;
import group.xuxiake.common.entity.Page;
import group.xuxiake.web.service.ImageService;
import group.xuxiake.common.entity.Result;
import org.apache.shiro.SecurityUtils;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.util.*;

@Service("imageService")
public class ImageServiceImpl implements ImageService {

    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_ALBUM_COVER_COUNT = 4;
    private static final TimeZone IMAGE_TIME_ZONE = TimeZone.getTimeZone("GMT+8");

    @Resource
    private UserFileMapper userFileMapper;
    @Resource
    private AppConfiguration appConfiguration;


    /*
     * 将一个集合中的图片按天为单位排序
     */
    public List<Map<Object, Object>> sortImgByDay(PageInfo<FileShowMedia> pageInfo) {
        List<FileShowMedia> list = pageInfo.getList();
        List<Map<Object, Object>> listSort = new ArrayList<>();
        if (list==null || list.isEmpty()) {
            return listSort;
        }
        Map<Long, List<FileShowMedia>> imagesByDay = new LinkedHashMap<>();
        for (FileShowMedia image : list) {
            Date shootTime = image.getFileMedia() == null ? null : image.getFileMedia().getShootTime();
            if (shootTime == null) {
                shootTime = image.getCreateTime();
                if (image.getFileMedia() == null) {
                    image.setFileMedia(new FileMedia());
                }
                image.getFileMedia().setShootTime(shootTime);
            }
            long day = getDay(shootTime);
            imagesByDay.computeIfAbsent(day, key -> new ArrayList<>()).add(image);
        }
        for (Map.Entry<Long, List<FileShowMedia>> entry : imagesByDay.entrySet()) {
            Map<Object, Object> dayImages = new LinkedHashMap<>();
            dayImages.put(entry.getKey(), entry.getValue());
            listSort.add(dayImages);
        }
        return listSort;
    }

    /*
     * 得到某一天零点的毫秒值
     */
    public Long getDay(Date date) {
        Calendar calendar = Calendar.getInstance(IMAGE_TIME_ZONE);
        calendar.setTime(date);
        calendar.set(Calendar.HOUR_OF_DAY, 0);
        calendar.set(Calendar.MINUTE, 0);
        calendar.set(Calendar.SECOND, 0);
        calendar.set(Calendar.MILLISECOND, 0);
        return calendar.getTimeInMillis();
    }

    @Override
    public Result toImgList(Page page) {
        User userNetdisk = (User) SecurityUtils.getSubject().getPrincipal();
        normalizePage(page);
        PageHelper.startPage(page.getPageNum(), page.getPageSize());
        List<FileShowMedia> list = userFileMapper.findAllImg(userNetdisk.getId());
        PageInfo<FileShowMedia> pageInfo = new PageInfo<>(list);
        Map<String, Object> map = new HashMap<>();
        map.put("pageInfo", pageInfo);
        map.put("list", sortImgByDay(pageInfo));
        map.put("nginxServer", appConfiguration.getFdfsNginxServer());
        Result result = new Result();
        result.setData(map);
        return result;
    }

    @Override
    public Result listAlbums(Page page) {
        User user = (User) SecurityUtils.getSubject().getPrincipal();
        normalizePage(page);
        AlbumSnapshot snapshot = buildAlbumSnapshot(user.getId());
        List<AlbumShow> albums = new ArrayList<>();
        for (UserFile directory : snapshot.directories) {
            AlbumMetrics metrics = snapshot.metrics.get(directory.getId());
            // 相册内容按当前文件夹直属媒体展示，空文件夹和仅包含子文件夹的目录不作为相册返回。
            if (metrics != null && metrics.directImageCount > 0) {
                albums.add(toAlbumShow(directory, metrics, snapshot.directoryById));
            }
        }
        Result result = new Result();
        result.setData(pageInfo(albums, page));
        return result;
    }

    @Override
    public Result albumDetail(Page page) {
        User user = (User) SecurityUtils.getSubject().getPrincipal();
        normalizePage(page);
        AlbumSnapshot snapshot = buildAlbumSnapshot(user.getId());
        Integer folderId = page.getParentId();
        if (!isOwnedAlbum(snapshot, folderId)) {
            return forbidden();
        }

        List<FileShowMedia> directImages = new ArrayList<>();
        for (FileShowMedia image : snapshot.images) {
            if (Objects.equals(image.getParentId(), folderId)) {
                directImages.add(image);
            }
        }
        List<AlbumShow> childAlbums = new ArrayList<>();
        for (UserFile directory : snapshot.directories) {
            if (Objects.equals(directory.getParentId(), folderId)) {
                childAlbums.add(toAlbumShow(directory, snapshot.metrics.get(directory.getId()), snapshot.directoryById));
            }
        }

        PageInfo<FileShowMedia> imagePage = pageInfo(directImages, page);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("album", folderId == -1 ? rootAlbum() :
                toAlbumShow(snapshot.directoryById.get(folderId), snapshot.metrics.get(folderId), snapshot.directoryById));
        data.put("path", albumPath(folderId, snapshot.directoryById));
        data.put("childAlbums", childAlbums);
        data.put("images", imagePage);
        data.put("list", sortImgByDay(imagePage));
        data.put("nginxServer", appConfiguration.getFdfsNginxServer());
        Result result = new Result();
        result.setData(data);
        return result;
    }

    private AlbumSnapshot buildAlbumSnapshot(Integer userId) {
        List<UserFile> directories = userFileMapper.findAllNormalDirectories(userId);
        List<FileShowMedia> images = userFileMapper.findAllImg(userId);
        Map<Integer, UserFile> directoryById = new HashMap<>();
        Map<Integer, AlbumMetrics> metrics = new HashMap<>();
        for (UserFile directory : directories) {
            directoryById.put(directory.getId(), directory);
            metrics.put(directory.getId(), new AlbumMetrics());
        }
        for (UserFile directory : directories) {
            AlbumMetrics parentMetrics = metrics.get(directory.getParentId());
            if (parentMetrics != null) {
                parentMetrics.childAlbumCount++;
            }
        }
        for (FileShowMedia image : images) {
            Integer directoryId = image.getParentId();
            boolean direct = true;
            Set<Integer> visited = new HashSet<>();
            while (directoryId != null && directoryId != -1 && visited.add(directoryId)) {
                AlbumMetrics albumMetrics = metrics.get(directoryId);
                UserFile directory = directoryById.get(directoryId);
                if (albumMetrics == null || directory == null) {
                    break;
                }
                albumMetrics.totalImageCount++;
                if (direct) {
                    albumMetrics.directImageCount++;
                }
                if (direct) {
                    albumMetrics.addCover(mediaCoverUrl(image));
                }
                direct = false;
                directoryId = directory.getParentId();
            }
        }
        return new AlbumSnapshot(directories, images, directoryById, metrics);
    }

    private String mediaCoverUrl(FileShowMedia media) {
        if (media.getFileOrigin() == null) {
            return null;
        }
        if (Objects.equals(media.getFileOrigin().getFileType(), NetdiskConstant.FILE_TYPE_OF_VIDEO)) {
            return media.getFileMedia() == null ? null : media.getFileMedia().getThumbnailUrl();
        }
        return media.getFileOrigin().getPreviewUrl();
    }

    private AlbumShow toAlbumShow(UserFile directory, AlbumMetrics metrics,
                                  Map<Integer, UserFile> directoryById) {
        AlbumShow album = new AlbumShow();
        album.setId(directory.getId());
        album.setParentId(directory.getParentId());
        album.setKey(directory.getKey());
        album.setName(directory.getFileName());
        album.setPathName(albumPathName(directory, directoryById));
        album.setCoverUrls(new ArrayList<>(metrics.coverUrls));
        album.setDirectImageCount(metrics.directImageCount);
        album.setTotalImageCount(metrics.totalImageCount);
        album.setChildAlbumCount(metrics.childAlbumCount);
        album.setUpdateTime(directory.getUpdateTime());
        return album;
    }

    private String albumPathName(UserFile directory, Map<Integer, UserFile> directoryById) {
        LinkedList<String> names = new LinkedList<>();
        Set<Integer> visited = new HashSet<>();
        UserFile current = directory;
        while (current != null && visited.add(current.getId())) {
            names.addFirst(current.getFileName());
            current = directoryById.get(current.getParentId());
        }
        return String.join(" / ", names);
    }

    private AlbumShow rootAlbum() {
        AlbumShow album = new AlbumShow();
        album.setId(-1);
        album.setName("我的相册");
        return album;
    }

    private List<AlbumPathItem> albumPath(Integer folderId, Map<Integer, UserFile> directoryById) {
        LinkedList<AlbumPathItem> path = new LinkedList<>();
        Set<Integer> visited = new HashSet<>();
        Integer currentId = folderId;
        while (currentId != null && currentId != -1 && visited.add(currentId)) {
            UserFile directory = directoryById.get(currentId);
            if (directory == null) {
                break;
            }
            path.addFirst(new AlbumPathItem(directory.getId(), directory.getFileName()));
            currentId = directory.getParentId();
        }
        path.addFirst(new AlbumPathItem(-1, "我的相册"));
        return path;
    }

    private boolean isOwnedAlbum(AlbumSnapshot snapshot, Integer folderId) {
        return folderId != null && (folderId == -1 || snapshot.directoryById.containsKey(folderId));
    }

    private Result forbidden() {
        Result result = new Result();
        result.setCode(NetdiskErrMsgConstant.FORBIDDEN);
        result.setMsg(NetdiskErrMsgConstant.getErrMessage(NetdiskErrMsgConstant.FORBIDDEN));
        return result;
    }

    private <T> PageInfo<T> pageInfo(List<T> source, Page page) {
        int pageNum = page.getPageNum();
        int pageSize = page.getPageSize();
        int fromIndex = Math.min((pageNum - 1) * pageSize, source.size());
        int toIndex = Math.min(fromIndex + pageSize, source.size());
        List<T> pageList = new ArrayList<>(source.subList(fromIndex, toIndex));
        PageInfo<T> pageInfo = new PageInfo<>();
        pageInfo.setPageNum(pageNum);
        pageInfo.setPageSize(pageSize);
        pageInfo.setTotal(source.size());
        pageInfo.setPages((source.size() + pageSize - 1) / pageSize);
        pageInfo.setSize(pageList.size());
        pageInfo.setList(pageList);
        return pageInfo;
    }

    private void normalizePage(Page page) {
        if (page.getPageNum() == null || page.getPageNum() < 1) {
            page.setPageNum(1);
        }
        if (page.getPageSize() == null || page.getPageSize() < 1) {
            page.setPageSize(15);
        } else if (page.getPageSize() > MAX_PAGE_SIZE) {
            page.setPageSize(MAX_PAGE_SIZE);
        }
    }

    private static class AlbumMetrics {
        private final List<String> coverUrls = new ArrayList<>();
        private int directImageCount;
        private int totalImageCount;
        private int childAlbumCount;

        private void addCover(String coverUrl) {
            if (coverUrl != null && coverUrls.size() < MAX_ALBUM_COVER_COUNT
                    && !coverUrls.contains(coverUrl)) {
                coverUrls.add(coverUrl);
            }
        }
    }

    private static class AlbumSnapshot {
        private final List<UserFile> directories;
        private final List<FileShowMedia> images;
        private final Map<Integer, UserFile> directoryById;
        private final Map<Integer, AlbumMetrics> metrics;

        private AlbumSnapshot(List<UserFile> directories, List<FileShowMedia> images,
                              Map<Integer, UserFile> directoryById,
                              Map<Integer, AlbumMetrics> metrics) {
            this.directories = directories;
            this.images = images;
            this.directoryById = directoryById;
            this.metrics = metrics;
        }
    }
}
