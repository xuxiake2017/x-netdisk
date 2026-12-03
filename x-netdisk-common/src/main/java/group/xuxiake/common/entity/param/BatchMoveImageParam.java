package group.xuxiake.common.entity.param;

import java.util.List;

public class BatchMoveImageParam {

    private List<String> fileKeys;

    private Integer targetParentId;

    private String newAlbumName;

    public List<String> getFileKeys() {
        return fileKeys;
    }

    public void setFileKeys(List<String> fileKeys) {
        this.fileKeys = fileKeys;
    }

    public Integer getTargetParentId() {
        return targetParentId;
    }

    public void setTargetParentId(Integer targetParentId) {
        this.targetParentId = targetParentId;
    }

    public String getNewAlbumName() {
        return newAlbumName;
    }

    public void setNewAlbumName(String newAlbumName) {
        this.newAlbumName = newAlbumName;
    }
}
