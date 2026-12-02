package group.xuxiake.web.service.impl;

import com.github.pagehelper.PageHelper;
import com.github.pagehelper.PageInfo;
import group.xuxiake.common.entity.User;
import group.xuxiake.common.entity.show.FileShowMedia;
import group.xuxiake.common.mapper.UserFileMapper;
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
            long day = getDay(image.getFileMedia().getShootTime());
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
}
