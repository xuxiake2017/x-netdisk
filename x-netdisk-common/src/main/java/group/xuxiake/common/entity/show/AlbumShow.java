package group.xuxiake.common.entity.show;

import lombok.Data;

import java.util.Date;
import java.util.List;

@Data
public class AlbumShow {
    private Integer id;
    private Integer parentId;
    private String key;
    private String name;
    private String pathName;
    private List<String> coverUrls;
    private Integer directImageCount;
    private Integer totalImageCount;
    private Integer childAlbumCount;
    private Date updateTime;
}
