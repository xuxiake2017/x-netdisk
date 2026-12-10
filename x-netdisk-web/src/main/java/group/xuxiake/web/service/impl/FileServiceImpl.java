package group.xuxiake.web.service.impl;

import com.drew.imaging.ImageProcessingException;
import group.xuxiake.common.entity.MP3Info;
import group.xuxiake.common.entity.*;
import group.xuxiake.common.entity.param.FileUploadParamByMD5;
import group.xuxiake.common.entity.param.BatchMoveImageParam;
import group.xuxiake.common.entity.show.FileShowMedia;
import group.xuxiake.common.entity.show.TextPreviewInfo;
import group.xuxiake.common.mapper.*;
import group.xuxiake.common.util.FileUtil;
import group.xuxiake.common.util.MP3Utils;
import group.xuxiake.common.util.NetdiskConstant;
import group.xuxiake.common.util.NetdiskErrMsgConstant;
import group.xuxiake.web.configuration.AppConfiguration;
import group.xuxiake.web.configuration.CustomConfiguration;
import group.xuxiake.common.entity.show.FilePathStore;
import group.xuxiake.web.handler.LowKbpsHandler;
import group.xuxiake.web.handler.VideoTransformHandler;
import group.xuxiake.web.service.FileService;
import group.xuxiake.web.service.RouteService;
import group.xuxiake.web.service.UserService;
import group.xuxiake.web.util.*;
import lombok.extern.slf4j.Slf4j;
import net.coobird.thumbnailator.Thumbnails;
import org.apache.commons.io.FileUtils;
import org.apache.commons.io.IOUtils;
import org.apache.commons.io.input.BoundedInputStream;
import org.apache.commons.io.output.ByteArrayOutputStream;
import org.apache.commons.lang3.StringUtils;
import org.apache.shiro.SecurityUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.core.task.TaskExecutor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.*;
import java.net.SocketTimeoutException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Slf4j
@Service("fileService")
public class FileServiceImpl implements FileService {
	private static final int MAX_BATCH_DELETE_SIZE = 100;
	private static final int MAX_BATCH_MOVE_SIZE = 100;
	private static final int IMAGE_PREVIEW_MAX_SIZE = 1920;
	private static final double IMAGE_PREVIEW_QUALITY = 0.82D;
	private static final int IMAGE_THUMBNAIL_MAX_SIZE = 400;
	private static final double IMAGE_THUMBNAIL_QUALITY = 0.78D;

	@Resource
	private UserService userService;
	@Autowired
	private HttpServletRequest request;
	@Autowired
	private HttpServletResponse response;
	@Resource
    private FastDFSClientWrapper fastDFSClientWrapper;
	@Resource
    private AppConfiguration appConfiguration;
	@Resource
	private RouteService routeService;
	@Resource
	private FileOriginMapper fileOriginMapper;
	@Resource
	private UserFileMapper userFileMapper;
	@Resource
	private FileMediaMapper fileMediaMapper;
	@Resource
	private UserMapper userMapper;
	@Resource
	private FileRecycleMapper fileRecycleMapper;
	@Resource
	private DocConverterUtil docConverterUtil;
	@Resource
	private FileDownloadUtil fileDownloadUtil;
	@Resource
	private StorageRollbackCleanupService storageRollbackCleanupService;
	@Resource(name = "mediaTaskExecutor")
	private TaskExecutor mediaTaskExecutor;

	private Integer getCurrentUserId() {
		User principal = (User) SecurityUtils.getSubject().getPrincipal();
		return principal == null ? null : principal.getId();
	}

	private UserFile findOwnedFileByKey(String fileKey) {
		Integer userId = getCurrentUserId();
		UserFile userFile = StringUtils.isEmpty(fileKey) ? null : userFileMapper.findFileByKey(fileKey);
		return userFile != null && userId != null && userId.equals(userFile.getUserId()) ? userFile : null;
	}

	private UserFile findOwnedFileById(Integer fileId) {
		Integer userId = getCurrentUserId();
		UserFile userFile = fileId == null ? null : userFileMapper.selectByPrimaryKey(fileId);
		return userFile != null && userId != null && userId.equals(userFile.getUserId()) ? userFile : null;
	}

	private boolean isOwnedDirectory(Integer parentId) {
		if (parentId == null) {
			return false;
		}
		if (parentId == -1) {
			return true;
		}
		UserFile parent = findOwnedFileById(parentId);
		return parent != null && Objects.equals(parent.getIsDir(), NetdiskConstant.FILE_IS_DIR);
	}

	private Result forbidden() {
		Result result = new Result();
		result.setCode(NetdiskErrMsgConstant.FORBIDDEN);
		return result;
	}

	private boolean isInvalidFileName(String fileName) {
		if (StringUtils.isBlank(fileName) || fileName.length() > 255
				|| ".".equals(fileName) || "..".equals(fileName)
				|| fileName.indexOf('/') >= 0 || fileName.indexOf('\\') >= 0) {
			return true;
		}
		for (int i = 0; i < fileName.length(); i++) {
			if (Character.isISOControl(fileName.charAt(i))) {
				return true;
			}
		}
		return false;
	}

	private void scheduleMediaTask(Runnable task, String[] cachePaths) {
		if (!TransactionSynchronizationManager.isSynchronizationActive()) {
			submitMediaTask(task, cachePaths);
			return;
		}
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() {
				submitMediaTask(task, cachePaths);
			}

			@Override
			public void afterCompletion(int status) {
				if (status != TransactionSynchronization.STATUS_COMMITTED) {
					deleteCacheFiles(cachePaths);
				}
			}
		});
	}

	private void submitMediaTask(Runnable task, String[] cachePaths) {
		try {
			mediaTaskExecutor.execute(task);
		} catch (RuntimeException e) {
			deleteCacheFiles(cachePaths);
			throw e;
		}
	}

	private void deleteCacheFiles(String[] cachePaths) {
		for (String path : cachePaths) {
			if (path != null) {
				FileUtils.deleteQuietly(new File(path));
			}
		}
	}

	private long currentUsedMemory(Integer userId) {
		Long usedMemory = userFileMapper.sumNormalFileSizeByUserId(userId);
		return usedMemory == null ? 0L : usedMemory;
	}

	private long verifiedCurrentUsedMemory(Integer userId) {
		int brokenFiles = userFileMapper.countNormalFilesWithoutOrigin(userId);
		if (brokenFiles > 0) {
			throw new IllegalStateException("存在缺失存储信息的正常文件，无法核算用户容量: " + brokenFiles);
		}
		return currentUsedMemory(userId);
	}

	private void cleanupStorageOnRollback(final String storagePath) {
		if (StringUtils.isBlank(storagePath) || !TransactionSynchronizationManager.isSynchronizationActive()) {
			return;
		}
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCompletion(int status) {
				if (status != TransactionSynchronization.STATUS_COMMITTED) {
					storageRollbackCleanupService.deleteOrQueue(storagePath);
				}
			}
		});
	}

	/**
	 * 检查文件MD5值是否在数据库存在
	 * @param md5Hex
	 * @return
	 */
	@Override
	public Result checkMd5(String md5Hex) {
		Result result = new Result();
		// 根据前端传来的文件MD5值去数据库查找
		FileOrigin fileOrigin = fileOriginMapper.findFileByMd5Hex(md5Hex);
		if (fileOrigin == null) {
			//服务器不存在该md5值
			result.setData(NetdiskErrMsgConstant.CHECKMD5_MD5_NOT_EXIST);
			result.setMsg(NetdiskErrMsgConstant.getErrMessage(NetdiskErrMsgConstant.CHECKMD5_MD5_NOT_EXIST));
		} else {
			//服务器存在该md5值
			result.setData(NetdiskErrMsgConstant.CHECKMD5_MD5_EXIST);
			result.setMsg(NetdiskErrMsgConstant.getErrMessage(NetdiskErrMsgConstant.CHECKMD5_MD5_EXIST));
		}
		return result;
	}

	/**
	 * 文件MD5值在数据库存在，假上传
	 * @param param
	 * @return
	 */
	@Transactional
	@Override
	public Result uploadMD5(FileUploadParamByMD5 param) {

		Result result = new Result();
		User userThreadContext = (User) SecurityUtils.getSubject().getPrincipal();
		User user = userMapper.selectByPrimaryKeyForUpdate(userThreadContext.getId());

		CustomConfiguration customConfiguration = appConfiguration.getCustomConfiguration();
		FileOrigin fileOrigin = fileOriginMapper.findFileByMd5HexForUpdate(param.getMd5Hex());
		if (fileOrigin == null) {
			result.setCode(NetdiskErrMsgConstant.CHECKMD5_MD5_NOT_EXIST);
			return result;
		}
		long fileSize = fileOrigin.getFileSize();
		if (!isOwnedDirectory(param.getParentId())) {
			return forbidden();
		}

        // 检查文件大小
		try {
			// 普通用户
			if (user.getUserStatus() == NetdiskConstant.USER_STATUS_NORMAL) {
				if (fileSize > customConfiguration.getFileSizeMax()) {
					result.setCode(NetdiskErrMsgConstant.CHECKMD5_OUT_OF_MEMORY_LIMIT);
					result.setMsg(NetdiskErrMsgConstant.getErrMessage(NetdiskErrMsgConstant.CHECKMD5_OUT_OF_MEMORY_LIMIT));
					return result;
				}
			}
			// vip用户
			if (user.getUserStatus() == NetdiskConstant.USER_STATUS_VIP) {
				if (fileSize > customConfiguration.getVipFileSizeMax()) {
					result.setCode(NetdiskErrMsgConstant.CHECKMD5_OUT_OF_MEMORY_LIMIT);
					result.setMsg(NetdiskErrMsgConstant.getErrMessage(NetdiskErrMsgConstant.CHECKMD5_OUT_OF_MEMORY_LIMIT));
					return result;
				}
			}

			// 查询剩余空间
			long totalMemory = user.getTotalMemory();
			long usedMemory = verifiedCurrentUsedMemory(user.getId());
			long availableMemory = totalMemory - usedMemory;
			if (availableMemory < fileSize) {
				result.setCode(NetdiskErrMsgConstant.CHECKMD5_AVAIABLE_MEMORY_NOT_ENOUGH);
				result.setMsg(NetdiskErrMsgConstant.getErrMessage(NetdiskErrMsgConstant.CHECKMD5_AVAIABLE_MEMORY_NOT_ENOUGH));
				return result;
			}

			usedMemory = usedMemory + fileSize;
			user.setUsedMemory(usedMemory);
			userMapper.updateByPrimaryKey(user);

			String fileKey = FileUtil.makeFileKey();
			UserFile userFile = new UserFile();
			userFile.setOriginId(fileOrigin.getId());
			userFile.setFileName(param.getFileRealName());
			userFile.setIsDir(NetdiskConstant.FILE_IS_NOT_DIR);
			userFile.setUserId(user.getId());
			userFile.setParentId(param.getParentId());
			userFile.setKey(fileKey);
			userFile.setStatus(NetdiskConstant.FILE_STATUS_OF_NORMAL);
			userFile.setCreateTime(new Date());
			userFile.setUpdateTime(new Date());
			userFileMapper.insertSelective(userFile);

			// userService.updatePrincipal();
			return result;
		} catch (Exception e) {
			log.error("检查md5失败", e);
			TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
		}
		result.setCode(NetdiskErrMsgConstant.CHECKMD5_FAILED);
		result.setMsg(NetdiskErrMsgConstant.getErrMessage(NetdiskErrMsgConstant.CHECKMD5_FAILED));
		return result;
	}

	/**
	 * 列出所有文件夹，用于文件移动
	 * @param parentId
	 * @return
	 */
	@Override
	public Result listAllDir(Integer parentId) {
		if(parentId == null ) {
			parentId = -1;
		}
		User user = (User) SecurityUtils.getSubject().getPrincipal();
		List<UserFile> fileList = userFileMapper.findAllDir(user.getId(), parentId);
		Result result = new Result();
		result.setData(fileList);
		return result;
	}

	/**
	 * 文件重命名
	 * @param param
	 * @return
	 */
	@Transactional
	@Override
	public Result reName(UserFile param) {
		Result result = new Result();
		if (param == null || StringUtils.isBlank(param.getKey()) || isInvalidFileName(param.getFileName())) {
			return Result.paramIsNull(result);
		}
		UserFile ownedFile = findOwnedFileByKey(param.getKey());
		if (ownedFile == null) {
			return forbidden();
		}
		param.setUserId(ownedFile.getUserId());
		param.setParentId(ownedFile.getParentId());
		param.setIsDir(ownedFile.getIsDir());

		if (param.getIsDir() == NetdiskConstant.FILE_IS_DIR) {
			UserFile userFile = ownedFile;
			if (param.getFileName().equals(userFile.getFileName())) {
				return result;
			}
			//是文件夹，要判断当前目录下是否有同名文件夹
			UserFile userFileByRealName = userFileMapper.findFileByRealName(param);
			if (userFileByRealName != null) {
				//该目录下有同名文件夹
				result.setCode(NetdiskErrMsgConstant.RENAME_FILE_NAME_EXIST);
				result.setMsg(NetdiskErrMsgConstant.getErrMessage(NetdiskErrMsgConstant.RENAME_FILE_NAME_EXIST));
				return result;
			}
		}
		UserFile update = new UserFile();
		update.setKey(ownedFile.getKey());
		update.setFileName(param.getFileName());
		update.setUpdateTime(new Date());
		userFileMapper.updateByKeySelective(update);
		return result;
	}

	/**
	 * 文件上传
	 * @param parentId
	 * @param md5Hex
	 * @param lastModifiedDate
	 * @param fileRealName
	 * @param file
	 * @return
	 */
	@Transactional
	@Override
	public Result fileUpload(Integer parentId, String md5Hex, Long lastModifiedDate, String fileRealName, MultipartFile file) {
		// 消息提示
		Result result = new Result();
        try {

			User userThreadContext = (User) SecurityUtils.getSubject().getPrincipal();
			User user = userMapper.selectByPrimaryKeyForUpdate(userThreadContext.getId());

			if (file == null || file.isEmpty()) {
				result.setCode(NetdiskErrMsgConstant.UPLOAD_FILE_IS_NULL);
				result.setMsg(NetdiskErrMsgConstant.getErrMessage(NetdiskErrMsgConstant.UPLOAD_FILE_IS_NULL));
				return result;
			}
			String clientMd5 = StringUtils.trimToNull(md5Hex);
			if (clientMd5 != null && !clientMd5.matches("(?i)^[0-9a-f]{32}$")) {
				result.setCode(NetdiskErrMsgConstant.UPLOAD_MD5_INVALID);
				result.setMsg(NetdiskErrMsgConstant.getErrMessage(NetdiskErrMsgConstant.UPLOAD_MD5_INVALID));
				return result;
			}
			if (StringUtils.isEmpty(fileRealName)) {
				// 得到上传的文件名称，
				fileRealName = file.getOriginalFilename();
			}
			// 得到上传文件的扩展名
			String fileExtName = "";
			if (fileRealName.contains(".")) {
				fileExtName = fileRealName.substring(fileRealName.lastIndexOf(".") + 1).toLowerCase(Locale.ROOT);
			}
			//文件大小
			long fileSize = file.getSize();
			CustomConfiguration customConfiguration = appConfiguration.getCustomConfiguration();
			long maxFileSize = user.getUserStatus() == NetdiskConstant.USER_STATUS_VIP
					? customConfiguration.getVipFileSizeMax() : customConfiguration.getFileSizeMax();
			if (fileSize > maxFileSize) {
				result.setCode(NetdiskErrMsgConstant.CHECKMD5_OUT_OF_MEMORY_LIMIT);
				return result;
			}
			// 查询剩余空间
			long totalMemory = user.getTotalMemory();
			long usedMemory = verifiedCurrentUsedMemory(user.getId());
			long availableMemory = totalMemory - usedMemory;
			if (availableMemory < fileSize) {
				result.setCode(NetdiskErrMsgConstant.UPLOAD_AVAIABLE_MEMORY_NOT_ENOUGH);
				result.setMsg(NetdiskErrMsgConstant.getErrMessage(NetdiskErrMsgConstant.UPLOAD_AVAIABLE_MEMORY_NOT_ENOUGH));
				return result;
			}
			//根据文件后缀判断文件类型
			Integer fileType = FileUtil.getFileType(fileExtName);
			if (parentId == null) {
				parentId = -1;
			}
			if (!isOwnedDirectory(parentId)) {
				return forbidden();
			}
			FastDFSClientWrapper.UploadResult uploadResult = fastDFSClientWrapper.uploadFileWithMd5(file);
			String filePath = uploadResult.getFilePath();
			cleanupStorageOnRollback(filePath);
			String calculatedMd5 = uploadResult.getMd5Hex();
			if (clientMd5 != null && !clientMd5.equalsIgnoreCase(calculatedMd5)) {
				log.warn("上传文件 MD5 校验失败: userId={}, fileName={}, clientMd5={}, calculatedMd5={}",
						user.getId(), fileRealName, clientMd5, calculatedMd5);
				result.setCode(NetdiskErrMsgConstant.UPLOAD_MD5_MISMATCH);
				result.setMsg(NetdiskErrMsgConstant.getErrMessage(NetdiskErrMsgConstant.UPLOAD_MD5_MISMATCH));
				TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
				return result;
			}
			String fileKey = FileUtil.makeFileKey();

			FileOrigin fileOrigin = new FileOrigin();
			fileOrigin.setFilePath(filePath);
			fileOrigin.setFileRealName(fileRealName);
			fileOrigin.setFileExtName(fileExtName);
			fileOrigin.setFileSize(fileSize);
			fileOrigin.setFileType(fileType);
			fileOrigin.setUserId(user.getId());
			fileOrigin.setMd5Hex(calculatedMd5);
			fileOrigin.setFileStatus(NetdiskConstant.DATA_NORMAL_STATUS);
			fileOrigin.setCreateTime(new Date());
			fileOrigin.setUpdateTime(new Date());

			fileOriginMapper.insertSelective(fileOrigin);

			UserFile userFile = new UserFile();
			userFile.setOriginId(fileOrigin.getId());
			userFile.setFileName(fileRealName);
			userFile.setIsDir(NetdiskConstant.FILE_IS_NOT_DIR);
			userFile.setUserId(user.getId());
			userFile.setParentId(parentId);
			userFile.setKey(fileKey);
			userFile.setStatus(NetdiskConstant.FILE_STATUS_OF_NORMAL);
			userFile.setCreateTime(new Date());
			userFile.setUpdateTime(new Date());

			userFileMapper.insertSelective(userFile);

			this.handleMediaFile(fileOrigin, lastModifiedDate);

			usedMemory = usedMemory + fileSize;
			user.setUsedMemory(usedMemory);
			userMapper.updateByPrimaryKey(user);

		} catch (SocketTimeoutException e) {
			e.printStackTrace();
			result.setCode(NetdiskErrMsgConstant.UPLOAD_TIMEOUT);
			result.setMsg(NetdiskErrMsgConstant.getErrMessage(NetdiskErrMsgConstant.UPLOAD_TIMEOUT));
			TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
			return result;
		} catch (Exception e) {
			log.error("上传文件失败", e);
			result.setCode(NetdiskErrMsgConstant.UPLOAD_FAILED);
			result.setMsg(NetdiskErrMsgConstant.getErrMessage(NetdiskErrMsgConstant.UPLOAD_FAILED));
			TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
			return result;
		}
		// userService.updatePrincipal();

		return result;
	}

	/**
	 * 处理媒体文件、转码
	 * @param fileOrigin
	 * @throws IOException
	 */
	public void handleMediaFile(FileOrigin fileOrigin, Long lastModifiedDate) throws IOException {

		// 获取系统临时文件夹
		String cacheParentPath = System.getProperty("java.io.tmpdir");
		cacheParentPath = cacheParentPath.replaceAll("\\\\", "/");
		String filePath = fileOrigin.getFilePath();
		String fdfsNginxServer = appConfiguration.getFdfsNginxServer();

		FileMedia fileMedia = new FileMedia();
		fileMedia.setOriginId(fileOrigin.getId());

		if ((fileOrigin.getFileType() == NetdiskConstant.FILE_TYPE_OF_WORD
				|| fileOrigin.getFileType() == NetdiskConstant.FILE_TYPE_OF_EXCEL
				|| fileOrigin.getFileType() == NetdiskConstant.FILE_TYPE_OF_POWERPOINT)
				&& !"csv".equals(fileOrigin.getFileExtName())) {

			byte[] bytes = fastDFSClientWrapper.downloadFile(filePath, inputStream -> {
				return docConverterUtil.docToPDF(inputStream, fileOrigin.getFileExtName());
			});
			if (bytes != null) {
				try (ByteArrayInputStream inputStream = new ByteArrayInputStream(bytes)) {
				String previewUrl = fastDFSClientWrapper.uploadFile(inputStream, bytes.length, "pdf");
				cleanupStorageOnRollback(previewUrl);
				previewUrl = fdfsNginxServer + "/" + previewUrl;
				fileOrigin.setPreviewUrl(previewUrl);
				fileOriginMapper.updateByPrimaryKeySelective(fileOrigin);
				}
			}
		}

		if (fileOrigin.getFileType() == NetdiskConstant.FILE_TYPE_OF_PDF) {

			String previewUrl = fdfsNginxServer + "/" + fileOrigin.getFilePath();
			fileOrigin.setPreviewUrl(previewUrl);
			fileOriginMapper.updateByPrimaryKeySelective(fileOrigin);
		}

		//获得图片的信息（拍摄时间、宽、高）
		if (fileOrigin.getFileType() == NetdiskConstant.FILE_TYPE_OF_PIC) {
			long fallbackShootTime = lastModifiedDate == null
					? fileOrigin.getCreateTime().getTime() : lastModifiedDate;
			try {
				Map<String, Object> imgInfo = fastDFSClientWrapper.downloadFile(filePath, inputStream -> {
					try {
						return ImageUtil.getImgInfo(inputStream, fallbackShootTime);
					} catch (ImageProcessingException e) {
						throw new IOException(e);
					}
				});
				fileMedia.setShootTime((Date) imgInfo.get("shootTime"));
				fileMedia.setImgHeight((Integer) imgInfo.get("imgHeight"));
				fileMedia.setImgWidth((Integer) imgInfo.get("imgWidth"));
				fileMedia.setGpsLocation((String) imgInfo.get("gpsLocation"));
			} catch (Exception e) {
				fileMedia.setShootTime(new Date(fallbackShootTime));
				fileMedia.setImgHeight(1000);
				fileMedia.setImgWidth(1000);
			}
			boolean animatedGif = "gif".equals(fileOrigin.getFileExtName());
			ImageUtil.ImageVariants variants = fastDFSClientWrapper.downloadFile(filePath,
					inputStream -> ImageUtil.createJpegVariants(inputStream,
							animatedGif ? 0 : IMAGE_PREVIEW_MAX_SIZE, IMAGE_PREVIEW_QUALITY,
							IMAGE_THUMBNAIL_MAX_SIZE, IMAGE_THUMBNAIL_QUALITY));
			String previewPath = filePath;
			if (!animatedGif) {
				try (ByteArrayInputStream previewInput = new ByteArrayInputStream(variants.getPreview())) {
					previewPath = fastDFSClientWrapper.uploadFile(previewInput, variants.getPreview().length, "jpg");
				}
				cleanupStorageOnRollback(previewPath);
			}
			String thumbnailPath;
			try (ByteArrayInputStream thumbnailInput = new ByteArrayInputStream(variants.getThumbnail())) {
				thumbnailPath = fastDFSClientWrapper.uploadFile(thumbnailInput, variants.getThumbnail().length, "jpg");
			}
			cleanupStorageOnRollback(thumbnailPath);

			String previewUrl = fdfsNginxServer + "/" + previewPath;
			String thumbnailUrl = fdfsNginxServer + "/" + thumbnailPath;
			fileOrigin.setPreviewUrl(previewUrl);
			fileOriginMapper.updateByPrimaryKeySelective(fileOrigin);
			fileMedia.setThumbnailUrl(thumbnailUrl);
		}
		// 对于上传上来的视频，开辟线程进行转码，方便在线播放
		if (fileOrigin.getFileType() == NetdiskConstant.FILE_TYPE_OF_VIDEO) {

			String cachePathBefore = FileUtil.makeCachePath(cacheParentPath, FileUtil.makeFileTempName(fileOrigin.getFileExtName()));
			String cachePathMiddle = FileUtil.makeCachePath(cacheParentPath, FileUtil.makeFileTempName("mp4"));
			String cachePathAfter = FileUtil.makeCachePath(cacheParentPath, FileUtil.makeFileTempName("mp4"));
			String thumbnailCachePath = FileUtil.makeCachePath(cacheParentPath, FileUtil.makeFileTempName("jpg"));
			String[] paths = {cachePathBefore, cachePathMiddle, cachePathAfter, thumbnailCachePath};
			scheduleMediaTask(new VideoTransformHandler(fileOriginMapper, fileMediaMapper,
					fastDFSClientWrapper, paths, fileOrigin, fdfsNginxServer, fileMedia, lastModifiedDate), paths);
		}
		if (fileOrigin.getFileType() == NetdiskConstant.FILE_TYPE_OF_MUSIC) {
			// 所有已识别音频统一转为 MP3，便于浏览器播放。

			String cachePathBefore = FileUtil.makeCachePath(cacheParentPath, FileUtil.makeFileTempName(fileOrigin.getFileExtName()));
			String cachePathAfter = FileUtil.makeCachePath(cacheParentPath, FileUtil.makeFileTempName("mp3"));

			fastDFSClientWrapper.downloadFile(filePath, new File(cachePathBefore));
			String[] paths = {cachePathBefore,cachePathAfter};

			fileMedia.setMusicArtist("未知歌手");
			if ("mp3".equals(fileOrigin.getFileExtName())) {
				ByteArrayOutputStream byteArrayOutputStream = null;
				ByteArrayInputStream byteArrayInputStream = null;
				String musicPoster = "";
				try {
					MP3Info mp3Info = MP3Utils.getMP3Info(paths[0]);
					if (mp3Info.getArtist() != null) {
						fileMedia.setMusicArtist(mp3Info.getArtist());
					}
					if (mp3Info.getAlbumImage() != null) {
						if (mp3Info.getAlbumImage().length > 1024 * 100) { // 封面大于100KB要进行缩略
							byteArrayInputStream = new ByteArrayInputStream(mp3Info.getAlbumImage());
							byteArrayOutputStream = new ByteArrayOutputStream();
							Thumbnails.of(byteArrayInputStream).size(1000, 1000).outputQuality(0.5D).toOutputStream(byteArrayOutputStream);
							byte[] bytes = byteArrayOutputStream.toByteArray();
							byteArrayInputStream = new ByteArrayInputStream(bytes);
							musicPoster = fastDFSClientWrapper.uploadFile(byteArrayInputStream, bytes.length, "jpg");
							cleanupStorageOnRollback(musicPoster);
						} else {
							byteArrayInputStream = new ByteArrayInputStream(mp3Info.getAlbumImage());
							musicPoster = fastDFSClientWrapper.uploadFile(byteArrayInputStream, mp3Info.getAlbumImage().length, "jpg");
							cleanupStorageOnRollback(musicPoster);
						}
						if (!StringUtils.isEmpty(musicPoster)) {
							musicPoster = fdfsNginxServer + "/" + musicPoster;
							fileMedia.setMusicPoster(musicPoster);
						}
					}
				} catch (Exception e) {
					log.warn("读取 MP3 元数据失败: {}", fileOrigin.getFilePath(), e);
				} finally {
					try {
						if (byteArrayOutputStream != null) {
							byteArrayOutputStream.close();
						}
						if (byteArrayInputStream != null) {
							byteArrayInputStream.close();
						}
					} catch (Exception e) {
						log.error(e.getMessage(), e);
					}
				}
			}
			// 异步生成统一的 MP3 预览文件。
			scheduleMediaTask(new LowKbpsHandler(fileOriginMapper, fastDFSClientWrapper, paths,
					fileOrigin, fdfsNginxServer), paths);
		}
		fileMediaMapper.insertSelective(fileMedia);
	}

	/**
	 * 创建文件夹
	 * @param param
	 * @return
	 */
	@Transactional
	@Override
	public Result mkDir(UserFile param) {

		Result result = new Result();
		User user = (User) SecurityUtils.getSubject().getPrincipal();

		if (param == null || StringUtils.isBlank(param.getFileName())) {
			result.setCode(NetdiskErrMsgConstant.MKDIR_NAME_IS_NULL);
			result.setMsg(NetdiskErrMsgConstant.getErrMessage(NetdiskErrMsgConstant.MKDIR_NAME_IS_NULL));
			return result;
		}
		if (isInvalidFileName(param.getFileName())) {
			result.setCode(NetdiskErrMsgConstant.MKDIR_NAME_INVALID);
			result.setMsg(NetdiskErrMsgConstant.getErrMessage(NetdiskErrMsgConstant.MKDIR_NAME_INVALID));
			return result;
		}
		if (!isOwnedDirectory(param.getParentId())) {
			return forbidden();
		}
		param.setUserId(user.getId());
		param.setId(null);
		param.setOriginId(null);

		UserFile userFile = userFileMapper.findFileByRealName(param);
		if(userFile != null) {
			result.setCode(NetdiskErrMsgConstant.MKDIR_NAME_EXIST);
			result.setMsg(NetdiskErrMsgConstant.getErrMessage(NetdiskErrMsgConstant.MKDIR_NAME_EXIST));
			return result;
		}
		String fileKey = FileUtil.makeFileKey();
		param.setKey(fileKey);
		param.setIsDir(NetdiskConstant.FILE_TYPE_OF_DIR);
		param.setCreateTime(new Date());
		param.setUpdateTime(new Date());
		param.setStatus(NetdiskConstant.FILE_STATUS_OF_NORMAL);
		userFileMapper.insertSelective(param);
		return result;
	}

	@Transactional
	@Override
	public Result deleteFile(String fileKey) {
		if (StringUtils.isAnyEmpty(fileKey)) {
			return paramError();
		}
		User userThreadContext = (User) SecurityUtils.getSubject().getPrincipal();
		if (userThreadContext == null) {
			return forbidden();
		}
		User user = userMapper.selectByPrimaryKeyForUpdate(userThreadContext.getId());
		UserFile userFile = userFileMapper.findOwnedFileByKeyForUpdate(fileKey, userThreadContext.getId());
		if (user == null || userFile == null) {
			return forbidden();
		}
		return deleteLockedFiles(user, Collections.singletonList(userFile));
	}

	@Transactional
	@Override
	public Result batchDeleteFiles(List<String> fileKeys) {
		if (fileKeys != null && fileKeys.size() > MAX_BATCH_DELETE_SIZE) {
			Result result = new Result();
			result.setCode(NetdiskErrMsgConstant.REQUEST_ERROR);
			result.setMsg("单次最多删除" + MAX_BATCH_DELETE_SIZE + "个文件");
			return result;
		}
		List<String> normalizedKeys = normalizeBatchKeys(fileKeys);
		if (normalizedKeys == null) {
			return paramError();
		}

		User principal = (User) SecurityUtils.getSubject().getPrincipal();
		if (principal == null) {
			return forbidden();
		}
		User user = userMapper.selectByPrimaryKeyForUpdate(principal.getId());
		if (user == null) {
			return forbidden();
		}
		List<UserFile> userFiles = new ArrayList<>(normalizedKeys.size());
		for (String fileKey : normalizedKeys) {
			UserFile userFile = userFileMapper.findOwnedFileByKeyForUpdate(fileKey, principal.getId());
			if (userFile == null) {
				return forbidden();
			}
			userFiles.add(userFile);
		}
		Result result = deleteLockedFiles(user, userFiles);
		if (Objects.equals(result.getCode(), NetdiskErrMsgConstant.REQUEST_SUCCESS)) {
			result.setData(Collections.singletonMap("deletedCount", userFiles.size()));
		}
		return result;
	}

	private List<String> normalizeBatchKeys(List<String> fileKeys) {
		if (fileKeys == null || fileKeys.isEmpty()) {
			return null;
		}
		Set<String> normalizedKeys = new LinkedHashSet<>();
		for (String fileKey : fileKeys) {
			String normalizedKey = StringUtils.trimToNull(fileKey);
			if (normalizedKey == null) {
				return null;
			}
			normalizedKeys.add(normalizedKey);
		}
		List<String> result = new ArrayList<>(normalizedKeys);
		Collections.sort(result);
		return result;
	}

	@Transactional
	@Override
	public Result batchMoveImages(BatchMoveImageParam param) {
		if (param == null || (param.getTargetParentId() == null) == StringUtils.isBlank(param.getNewAlbumName())) {
			return paramError();
		}
		List<String> fileKeys = param.getFileKeys();
		if (fileKeys != null && fileKeys.size() > MAX_BATCH_MOVE_SIZE) {
            return requestError("单次最多添加" + MAX_BATCH_MOVE_SIZE + "个文件");
		}
		List<String> normalizedKeys = normalizeBatchKeys(fileKeys);
		if (normalizedKeys == null) {
			return paramError();
		}

		User principal = (User) SecurityUtils.getSubject().getPrincipal();
		if (principal == null) {
			return forbidden();
		}
		List<UserFile> images = new ArrayList<>(normalizedKeys.size());
		for (String fileKey : normalizedKeys) {
			UserFile image = userFileMapper.findOwnedFileByKeyForUpdate(fileKey, principal.getId());
			if (image == null) {
				return forbidden();
			}
			FileOrigin origin = fileOriginMapper.findByUserFileId(image.getId());
			if (!Objects.equals(image.getIsDir(), NetdiskConstant.FILE_IS_NOT_DIR)
					|| origin == null
                    || (!Objects.equals(origin.getFileType(), NetdiskConstant.FILE_TYPE_OF_PIC)
                    && !Objects.equals(origin.getFileType(), NetdiskConstant.FILE_TYPE_OF_VIDEO))) {
                return requestError("只能添加照片或视频到相册");
			}
			images.add(image);
		}

		Integer targetParentId = param.getTargetParentId();
		boolean albumCreated = false;
		if (targetParentId == null) {
			UserFile album = new UserFile();
			album.setParentId(-1);
			album.setFileName(StringUtils.trim(param.getNewAlbumName()));
			Result createResult = mkDir(album);
			if (!Objects.equals(createResult.getCode(), NetdiskErrMsgConstant.REQUEST_SUCCESS)) {
				return createResult;
			}
			targetParentId = album.getId();
			albumCreated = true;
		} else if (userFileMapper.findOwnedDirectoryByIdForUpdate(targetParentId, principal.getId()) == null) {
			return forbidden();
		}

		int movedCount = 0;
		int skippedCount = 0;
		Set<Integer> sourceParentIds = new LinkedHashSet<>();
		for (UserFile image : images) {
			if (Objects.equals(image.getParentId(), targetParentId)) {
				skippedCount++;
				continue;
			}
			sourceParentIds.add(image.getParentId());
			UserFile update = new UserFile();
			update.setId(image.getId());
			update.setParentId(targetParentId);
			update.setUpdateTime(new Date());
			if (userFileMapper.updateByPrimaryKeySelective(update) != 1) {
				throw new IllegalStateException("批量添加照片到相册失败");
			}
			movedCount++;
		}

		Map<String, Object> data = new LinkedHashMap<>();
		data.put("targetParentId", targetParentId);
		data.put("movedCount", movedCount);
		data.put("skippedCount", skippedCount);
		data.put("albumCreated", albumCreated);
		data.put("sourceParentIds", new ArrayList<>(sourceParentIds));
		return new Result(data);
	}

	private Result requestError(String message) {
		Result result = new Result();
		result.setCode(NetdiskErrMsgConstant.REQUEST_ERROR);
		result.setMsg(message);
		return result;
	}

	private Result deleteLockedFiles(User user, List<UserFile> userFiles) {
		List<FileRecycle> recycles = new ArrayList<>(userFiles.size());
		for (UserFile userFile : userFiles) {
			FileRecycle recycle = deleteLockedFile(user, userFile);
			if (recycle == null) {
				TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
				return deleteFailed();
			}
			recycles.add(recycle);
		}

		// 以剩余正常文件为准统一校准容量，避免批量删除时重复汇总。
		int brokenFiles = userFileMapper.countNormalFilesWithoutOrigin(user.getId());
		if (brokenFiles == 0) {
			user.setUsedMemory(currentUsedMemory(user.getId()));
		} else {
			log.error("删除后未自动校准容量，仍存在缺失存储信息的正常文件: userId={}, count={}",
					user.getId(), brokenFiles);
		}
		if (userMapper.updateByPrimaryKeySelective(user) != 1) {
			throw new IllegalStateException("删除文件后更新用户容量失败");
		}
		registerRecycleCleanupTasks(recycles);
		return new Result();
	}

	private FileRecycle deleteLockedFile(User user, UserFile userFile) {
		/** 	fileStatus
		 0 正常
		 1 主动删除
		 2 因删除文件夹被动删除*/

		// 先标记当前节点为主动删除，deleteDir 只会把子节点置为被动删除
		Integer tag1 = userFileMapper.deleteFile(userFile.getKey());
		if (tag1 == null || tag1 != 1) {
			log.warn("删除文件未更新根节点: userId={}, fileId={}, fileKey={}, affectedRows={}",
					user.getId(), userFile.getId(), userFile.getKey(), tag1);
			return null;
		}

		if (userFile.getIsDir() == NetdiskConstant.FILE_IS_DIR) {
			// 根节点已经是主动删除，只将仍为正常状态的子节点置为被动删除。
			userFileMapper.deleteDir(userFile.getId());
		}

		FileRecycle recycle = new FileRecycle();
		Date deleteTime = new Date();
		recycle.setDeleteTime(deleteTime);
		recycle.setDeleteUserId(user.getId());
		recycle.setFileId(userFile.getId());
		// long delayTime = 10*24*60*60*1000;
		// 设置超时时间，这个时间之类，文件还能从回收站恢复
		long delayTime = appConfiguration.getCustomConfiguration().getRecycleDelayTime();
		Date overTime = new Date(deleteTime.getTime() + delayTime);
		recycle.setOverTime(overTime);
		recycle.setRecycleStatus(NetdiskConstant.RECYCLE_STATUS_FILE_DEL);
		Integer tag3 = fileRecycleMapper.insertSelective(recycle);
		if (tag3 == null || tag3 <= 0) {
			log.warn("删除文件创建回收站记录失败: userId={}, fileId={}, fileKey={}, affectedRows={}",
					user.getId(), userFile.getId(), userFile.getKey(), tag3);
			return null;
		}
		return recycle;
	}

	private void registerRecycleCleanupTasks(List<FileRecycle> recycles) {
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() {
				for (FileRecycle recycle : recycles) {
					try {
						routeService.postMsgToRoute(recycle.getRecycleId().toString(),
								appConfiguration.getDelFilePath(), recycle, Result.class);
					} catch (RuntimeException e) {
						log.error("创建回收站清理任务失败: {}", recycle.getRecycleId(), e);
					}
				}
			}
		});
	}

	private Result paramError() {
		Result result = new Result();
		result.setCode(NetdiskErrMsgConstant.PARAM_IS_NULL);
		return result;
	}

	private Result deleteFailed() {
		Result result = new Result();
		result.setCode(NetdiskErrMsgConstant.DELETE_FILE_FAILED);
		return result;
	}

	/**
	 * 移动文件
	 * @param param fileKey parentId
	 * @return
	 */
	@Transactional
	@Override
	public Result moveFile(UserFile param) {

		Result result = new Result();
		if (param == null || StringUtils.isEmpty(param.getKey()) || !isOwnedDirectory(param.getParentId())) {
			return forbidden();
		}
		UserFile userFile = findOwnedFileByKey(param.getKey());
		if (userFile == null) {
			return forbidden();
		}
		if (Objects.equals(userFile.getIsDir(), NetdiskConstant.FILE_IS_DIR)
				&& (Objects.equals(userFile.getId(), param.getParentId())
				|| userFileMapper.findChildIds(userFile.getId()).contains(param.getParentId()))) {
			result.setCode(NetdiskErrMsgConstant.MOVEFILE_FAILED);
			result.setMsg("不能将文件夹移动到自身或其子目录");
			return result;
		}
		if (userFile.getIsDir() == NetdiskConstant.FILE_IS_DIR) {
			UserFile searchParam = new UserFile();
			searchParam.setParentId(param.getParentId());
			searchParam.setFileName(userFile.getFileName());
			searchParam.setUserId(userFile.getUserId());
			UserFile searchResult = userFileMapper.findFileByRealName(searchParam);
			if (searchResult != null) {
				// 移动失败，目标目录存在同名文件夹
				result.setCode(NetdiskErrMsgConstant.MOVEFILE_TARGET_DIR_EXIST_SAME_NAME_DIR);
				result.setMsg(NetdiskErrMsgConstant.getErrMessage(NetdiskErrMsgConstant.MOVEFILE_TARGET_DIR_EXIST_SAME_NAME_DIR));
				return result;
			}
		}

		userFile.setParentId(param.getParentId());
		userFileMapper.updateByPrimaryKeySelective(userFile);
		return result;
	}

	/**
	 * 查找文件路径（文件名）
	 * @param parentId
	 * @return
	 */
	@Override
	public Result findPathname(Integer parentId) {

		Result result = new Result();
		if (!isOwnedDirectory(parentId)) {
			return forbidden();
		}
		Map<String, Object> map = new HashMap<>();
		map.put("parentId", parentId);
		if (parentId == -1) {
			map.put("pathname", "/");
		}else {
			map.put("pathname", userFileMapper.findPathname(parentId));
		}
		result.setData(map);
		return result;
	}

	/**
	 * 文件下载
	 * @param fileKey
	 */
	@Override
	public void downLoad(String fileKey) {

		UserFile userFile = findOwnedFileByKey(fileKey);
		if (userFile == null) {
			response.setStatus(HttpServletResponse.SC_FORBIDDEN);
			return;
		}
		try {
			fileDownloadUtil.download(userFile, response);
		} catch (Exception e) {
			log.error("文件下载失败", e);
			if (!response.isCommitted()) {
				response.setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
			}
		}
	}

	/**
	 * 查找父文件下所有子文件
	 * @param fileId
	 * @return
	 */
	@Override
	public Result findChildIds(Integer fileId) {

		Result result = new Result();
		if (findOwnedFileById(fileId) == null) {
			return forbidden();
		}
		List<Integer> childIds = userFileMapper.findChildIds(fileId);
		result.setData(childIds);
		return result;
	}

	/**
	 * 前端页面搜索后，点击文件夹跳转，得到储存的文件路径
	 * @param fileId
	 * @return
	 */
	@Override
	public Result getPathStore(Integer fileId) {

		Result result = new Result();
		if (findOwnedFileById(fileId) == null) {
			return forbidden();
		}

		String path = userFileMapper.findIdPath(fileId);
		String[] ids = path.split("/");
		List<FilePathStore> paths = new ArrayList<>();
		for (String id : ids) {
			FilePathStore filePathStore = new FilePathStore();
			if ("-1".equals(id)) {
				filePathStore.setParentId(-1);
				filePathStore.setFileRealName("全部文件");
				paths.add(filePathStore);
				continue;
			}
			UserFile userFile = userFileMapper.selectByPrimaryKey(new Integer(id));

			filePathStore.setParentId(userFile.getId());
			filePathStore.setFileRealName(userFile.getFileName());
			paths.add(filePathStore);
		}
		result.setData(paths);
		return result;
	}

	/**
	 * findById
	 * @param id
	 * @return
	 */
	@Override
	public Result findById(Integer id) {

		Result result = new Result();
		if (id == null || id <= 0) {
			return Result.paramIsNull(result);
		}
		UserFile userFile = findOwnedFileById(id);
		if (userFile == null) {
			return forbidden();
		}
		result.setData(userFile);
		return result;
	}

	/**
	 * 获取文件媒体信息
	 * @param fileKey
	 * @return
	 */
	@Override
	public Result getFileMediaInfo(String fileKey) {

		Result result = new Result();
		if (findOwnedFileByKey(fileKey) == null) {
			return forbidden();
		}
		FileShowMedia fileShowMedia = fileMediaMapper.getFileMediaInfo(fileKey);
		result.setData(fileShowMedia);
		return result;
	}

	@Override
	public Result previewText(String fileKey) {
		Result result = new Result();
		if (StringUtils.isBlank(fileKey)) {
			return Result.paramIsNull(result);
		}
		UserFile userFile = findOwnedFileByKey(fileKey);
		if (userFile == null) {
			return forbidden();
		}
		FileOrigin fileOrigin = fileOriginMapper.findByUserFileId(userFile.getId());
		if (fileOrigin == null || StringUtils.isBlank(fileOrigin.getFilePath())) {
			result.setCode(NetdiskErrMsgConstant.TEXT_PREVIEW_FAILED);
			return result;
		}
		String extension = StringUtils.lowerCase(fileOrigin.getFileExtName(), Locale.ROOT);
		if (!"txt".equals(extension) && !"csv".equals(extension)) {
			result.setCode(NetdiskErrMsgConstant.TEXT_PREVIEW_FORMAT_UNSUPPORTED);
			return result;
		}
		Long fileSize = fileOrigin.getFileSize();
		Long sizeLimit = appConfiguration.getCustomConfiguration().getTextPreviewSizeMax();
		if (fileSize == null || fileSize < 0 || sizeLimit == null || sizeLimit <= 0 || fileSize > sizeLimit) {
			result.setCode(NetdiskErrMsgConstant.TEXT_PREVIEW_TOO_LARGE);
			return result;
		}
		try {
			byte[] bytes = fastDFSClientWrapper.downloadFile(fileOrigin.getFilePath(), inputStream ->
					IOUtils.toByteArray(new BoundedInputStream(inputStream, sizeLimit + 1)));
			if (bytes.length > sizeLimit) {
				result.setCode(NetdiskErrMsgConstant.TEXT_PREVIEW_TOO_LARGE);
				return result;
			}
			String encoding = FileUtil.getTextEncoding(bytes);
			byte[] utf8Bytes = FileUtil.textEncodingConvert(bytes);
			TextPreviewInfo preview = new TextPreviewInfo();
			preview.setFileKey(fileKey);
			preview.setFileName(userFile.getFileName());
			preview.setFileExtName(extension);
			preview.setFileSize(fileSize);
			preview.setEncoding(encoding);
			preview.setContent(new String(utf8Bytes, StandardCharsets.UTF_8));
			result.setData(preview);
			return result;
		} catch (Exception e) {
			log.error("文本预览加载失败: userId={}, fileKey={}", getCurrentUserId(), fileKey, e);
			result.setCode(NetdiskErrMsgConstant.TEXT_PREVIEW_FAILED);
			return result;
		}
	}
}
