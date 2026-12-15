package group.xuxiake.web.util;

import com.drew.imaging.ImageMetadataReader;
import com.drew.imaging.ImageProcessingException;
import com.drew.imaging.png.PngChunkType;
import com.drew.metadata.Directory;
import com.drew.metadata.Metadata;
import com.drew.lang.GeoLocation;
import com.drew.metadata.bmp.BmpHeaderDirectory;
import com.drew.metadata.exif.ExifDirectoryBase;
import com.drew.metadata.exif.ExifIFD0Directory;
import com.drew.metadata.exif.ExifSubIFDDirectory;
import com.drew.metadata.exif.GpsDirectory;
import com.drew.metadata.file.FileSystemDirectory;
import com.drew.metadata.gif.GifHeaderDirectory;
import com.drew.metadata.jpeg.JpegDirectory;
import com.drew.metadata.png.PngDirectory;
import net.coobird.thumbnailator.Thumbnails;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.DateTimeException;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

public class ImageUtil {

	private static final TimeZone DEFAULT_EXIF_TIME_ZONE = TimeZone.getTimeZone("GMT+08:00");

	/**
	 * 从原图生成列表缩略图和点击预览图。派生图统一使用 JPEG，透明区域以白色填充。
	 */
	public static ImageVariants createJpegVariants(InputStream inputStream,
			int previewMaxSize, double previewQuality,
			int thumbnailMaxSize, double thumbnailQuality) throws IOException {
		BufferedImage source = ImageIO.read(inputStream);
		if (source == null) {
			throw new IOException("无法解析图片内容");
		}
		byte[] preview = previewMaxSize > 0
				? createJpegVariant(source, previewMaxSize, previewQuality) : null;
		byte[] thumbnail = createJpegVariant(source, thumbnailMaxSize, thumbnailQuality);
		return new ImageVariants(preview, thumbnail);
	}

	private static byte[] createJpegVariant(BufferedImage source, int maxSize, double quality)
			throws IOException {
		if (maxSize <= 0 || quality <= 0D || quality > 1D) {
			throw new IllegalArgumentException("图片派生参数不合法");
		}
		int sourceWidth = source.getWidth();
		int sourceHeight = source.getHeight();
		double scale = Math.min(1D, (double) maxSize / Math.max(sourceWidth, sourceHeight));
		int targetWidth = Math.max(1, (int) Math.round(sourceWidth * scale));
		int targetHeight = Math.max(1, (int) Math.round(sourceHeight * scale));

		BufferedImage resized = Thumbnails.of(source)
				.size(targetWidth, targetHeight)
				.asBufferedImage();
		BufferedImage rgbImage = new BufferedImage(resized.getWidth(), resized.getHeight(),
				BufferedImage.TYPE_INT_RGB);
		Graphics2D graphics = rgbImage.createGraphics();
		try {
			graphics.setColor(Color.WHITE);
			graphics.fillRect(0, 0, rgbImage.getWidth(), rgbImage.getHeight());
			graphics.drawImage(resized, 0, 0, null);
		} finally {
			graphics.dispose();
		}

		try (ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
			Thumbnails.of(rgbImage)
					.scale(1D)
					.outputFormat("jpg")
					.outputQuality(quality)
					.toOutputStream(outputStream);
			return outputStream.toByteArray();
		}
	}

	public static class ImageVariants {
		private final byte[] preview;
		private final byte[] thumbnail;

		public ImageVariants(byte[] preview, byte[] thumbnail) {
			this.preview = preview;
			this.thumbnail = thumbnail;
		}

		public byte[] getPreview() {
			return preview;
		}

		public byte[] getThumbnail() {
			return thumbnail;
		}
	}

	public static Map<String, Object> getImgInfo(InputStream is, Long lastModifiedDate) throws ImageProcessingException, IOException {

		Map<String, Object> map = new HashMap<>();
		Date fileModifiedDate = null;
		Date dateTime = null;
		Date dateTimeOriginal = null;
		String gpsLocation = null;
		Integer imgWidth = null;
		Integer imgHeight = null;

		Metadata metadata = ImageMetadataReader.readMetadata(is);
		ExifSubIFDDirectory exifSubIFD = metadata.getFirstDirectoryOfType(ExifSubIFDDirectory.class);
		ExifIFD0Directory exifIFD0 = metadata.getFirstDirectoryOfType(ExifIFD0Directory.class);
		dateTimeOriginal = getExifDate(exifSubIFD, ExifDirectoryBase.TAG_DATETIME_ORIGINAL,
				exifSubIFD, ExifDirectoryBase.TAG_TIME_ZONE_ORIGINAL);
		dateTime = getExifDate(exifIFD0, ExifDirectoryBase.TAG_DATETIME,
				exifSubIFD, ExifDirectoryBase.TAG_TIME_ZONE);
		Iterable<Directory> directories = metadata.getDirectories();
		for (Directory directory : directories) {
			//获取图片最后修改时间
			if (directory instanceof FileSystemDirectory) {
				fileModifiedDate = directory.getDate(FileSystemDirectory.TAG_FILE_MODIFIED_DATE);
			}
			if (directory instanceof GpsDirectory) {
				gpsLocation = formatGpsLocation(((GpsDirectory) directory).getGeoLocation());
			}

			//获取图片的长、宽
			//jpeg
			if (directory instanceof JpegDirectory) {
				imgWidth = directory.getInteger(JpegDirectory.TAG_IMAGE_WIDTH);
				imgHeight = directory.getInteger(JpegDirectory.TAG_IMAGE_HEIGHT);
			}
			//png
			if (directory instanceof PngDirectory) {
				PngDirectory pngDirectory = (PngDirectory) directory;
				PngChunkType pngChunkType = pngDirectory.getPngChunkType();
				if (pngChunkType.equals(PngChunkType.IHDR)) {
					imgWidth = directory.getInteger(PngDirectory.TAG_IMAGE_WIDTH);
					imgHeight = directory.getInteger(PngDirectory.TAG_IMAGE_HEIGHT);
				}
			}
			//gif
			if (directory instanceof GifHeaderDirectory) {
				imgWidth = directory.getInteger(GifHeaderDirectory.TAG_IMAGE_WIDTH);
				imgHeight = directory.getInteger(GifHeaderDirectory.TAG_IMAGE_HEIGHT);
			}
			// bmp
			if (directory instanceof BmpHeaderDirectory) {
				imgWidth = directory.getInteger(BmpHeaderDirectory.TAG_IMAGE_WIDTH);
				imgHeight = directory.getInteger(BmpHeaderDirectory.TAG_IMAGE_HEIGHT);
			}
		}
		map.put("shootTime", selectShootTime(dateTimeOriginal, dateTime, fileModifiedDate, lastModifiedDate));
		map.put("imgWidth", imgWidth);
		map.put("imgHeight", imgHeight);
		if (gpsLocation != null) {
			map.put("gpsLocation", gpsLocation);
		}
		return map;
	}

	private static Date getExifDate(Directory dateDirectory, int dateTag,
			ExifSubIFDDirectory offsetDirectory, int offsetTag) {
		if (dateDirectory == null) {
			return null;
		}
		String offset = offsetDirectory == null ? null : offsetDirectory.getString(offsetTag);
		return dateDirectory.getDate(dateTag, parseExifTimeZone(offset));
	}

	private static TimeZone parseExifTimeZone(String offset) {
		if (offset == null || offset.trim().isEmpty()) {
			return (TimeZone) DEFAULT_EXIF_TIME_ZONE.clone();
		}
		try {
			ZoneOffset zoneOffset = ZoneOffset.of(offset.trim());
			return TimeZone.getTimeZone("GMT" + zoneOffset.getId());
		} catch (DateTimeException ignored) {
			return (TimeZone) DEFAULT_EXIF_TIME_ZONE.clone();
		}
	}

	private static String formatGpsLocation(GeoLocation geoLocation) {
		if (geoLocation == null) {
			return null;
		}
		return formatGpsLocation(geoLocation.getLatitude(), geoLocation.getLongitude());
	}

	static String formatGpsLocation(double latitude, double longitude) {
		if (!Double.isFinite(latitude) || !Double.isFinite(longitude)
				|| latitude < -90D || latitude > 90D
				|| longitude < -180D || longitude > 180D) {
			return null;
		}
		return String.format(Locale.ROOT, "%.6f,%.6f", latitude, longitude);
	}

	private static Date selectShootTime(Date dateTimeOriginal, Date dateTime,
			Date fileModifiedDate, Long lastModifiedDate) {
		if (dateTimeOriginal != null) {
			return dateTimeOriginal;
		}
		if (dateTime != null) {
			return dateTime;
		}
		if (fileModifiedDate != null) {
			return fileModifiedDate;
		}
		return new Date(lastModifiedDate == null ? System.currentTimeMillis() : lastModifiedDate);
	}
}
