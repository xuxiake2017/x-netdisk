ALTER TABLE `x_file_media`
    CHANGE COLUMN `reserve_column_1` `gps_location`
    VARCHAR(255) CHARACTER SET utf8 COLLATE utf8_general_ci NULL DEFAULT NULL
    COMMENT '媒体经纬度（纬度,经度）';
