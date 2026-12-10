package group.xuxiake.web.util;

import group.xuxiake.common.entity.FileMedia;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 用于视音频转码的工具类
 * @author 13155
 *
 */
@Slf4j
public class ConvertVideoUtil {

	private static String FFMPEG_PATH_OF_LINUX = "/usr/bin/./ffmpeg";
	private static String FFPROBE_PATH_OF_LINUX = "/usr/bin/./ffprobe";
	private static String QT_FASTSTART_PATH_OF_LINUX = "/usr/bin/./qt-faststart";
	private static String FFMPEG_PATH_OF_WINDOWS = "D:\\tools\\ffmpeg\\bin\\ffmpeg";
	private static String FFPROBE_PATH_OF_WINDOWS = "D:\\tools\\ffmpeg\\bin\\ffprobe";
	private static String QT_FASTSTART_PATH_OF_WINDOWS = "D:\\tools\\ffmpeg\\bin\\qt-faststart";
	private static final long PROCESS_TIMEOUT_MINUTES = 30;
	static final int PROCESS_OUTPUT_MAX_CHARS = 64 * 1024;
	private static final Pattern ISO_6709_LOCATION_PATTERN = Pattern.compile(
			"^\\s*([+-]\\d{2}(?:\\.\\d+)?)([+-]\\d{3}(?:\\.\\d+)?)(?:[+-]\\d+(?:\\.\\d+)?)?/?\\s*$");
	private static final Pattern DECIMAL_LOCATION_PATTERN = Pattern.compile(
			"^\\s*([+-]?(?:\\d+(?:\\.\\d+)?)),\\s*([+-]?(?:\\d+(?:\\.\\d+)?))\\s*$");

	private static String executeCommand(List<String> command, String operation) {
		Process process = null;
		try {
			process = new ProcessBuilder(command).redirectErrorStream(true).start();
			ProcessOutputCollector outputCollector = new ProcessOutputCollector(process.getInputStream());
			outputCollector.start();
			if (!process.waitFor(PROCESS_TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
				process.destroyForcibly();
				outputCollector.join(5000L);
				throw new IllegalStateException(operation + "超时，输出：" + outputCollector.getOutput());
			}
			outputCollector.join();
			if (process.exitValue() != 0) {
				throw new IllegalStateException(operation + "失败，退出码：" + process.exitValue()
						+ "，输出：" + outputCollector.getOutput());
			}
			return outputCollector.getOutput();
		} catch (IOException e) {
			throw new IllegalStateException(operation + "启动失败", e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			if (process != null) {
				process.destroyForcibly();
			}
			throw new IllegalStateException(operation + "被中断", e);
		}
	}

	//判断当前运行环境
	public static boolean isLinux(){
		String osName = System.getProperty("os.name");
		if(osName.indexOf("Linux") != -1){
			return true;
		}
		return false;
		
	}
	public static boolean checkfile(String path) {
		File file = new File(path);
		if (!file.isFile()) {
			return false;
		}
		return true;
	}

	/**
	 * 使用镜像中安装的 ffprobe 获取视频信息，避免依赖 JAVE 内置的旧版 FFmpeg。
	 */
	public static void readVideoInfo(File videoFile, FileMedia fileMedia, Long lastModifiedDate) {
		List<String> command = new ArrayList<>();
		command.add(isLinux() ? FFPROBE_PATH_OF_LINUX : FFPROBE_PATH_OF_WINDOWS);
		command.add("-v");
		command.add("error");
		command.add("-select_streams");
		command.add("v:0");
		command.add("-show_entries");
		String metadataTags = "creation_time,com.apple.quicktime.creationdate,location,location-eng,"
				+ "com.apple.quicktime.location.ISO6709";
		command.add("stream=width,height:stream_tags=" + metadataTags
				+ ":format=duration:format_tags=" + metadataTags);
		command.add("-of");
		command.add("default=noprint_wrappers=1");
		command.add(videoFile.getAbsolutePath());

		applyVideoInfo(executeCommand(command, "视频信息读取"), fileMedia, lastModifiedDate);
	}

	static void applyVideoInfo(String output, FileMedia fileMedia, Long lastModifiedDate) {
		Integer width = null;
		Integer height = null;
		Double durationSeconds = null;
		Date shootTime = null;
		String gpsLocation = null;
		for (String line : output.split("\\R")) {
			String[] item = line.trim().split("=", 2);
			if (item.length != 2) {
				continue;
			}
			switch (item[0].toLowerCase(Locale.ROOT)) {
			case "width":
				width = Integer.valueOf(item[1]);
				break;
			case "height":
				height = Integer.valueOf(item[1]);
				break;
			case "duration":
				durationSeconds = Double.valueOf(item[1]);
				break;
			case "tag:creation_time":
			case "tag:com.apple.quicktime.creationdate":
				if (shootTime == null) {
					shootTime = parseVideoDate(item[1]);
				}
				break;
			case "tag:location":
			case "tag:location-eng":
			case "tag:com.apple.quicktime.location.iso6709":
				if (gpsLocation == null) {
					gpsLocation = parseVideoLocation(item[1]);
				}
				break;
			default:
				break;
			}
		}
		if (width == null || height == null || durationSeconds == null) {
			throw new IllegalStateException("视频信息不完整：" + output);
		}
		fileMedia.setVideoWidth(width);
		fileMedia.setVideoHeight(height);
		fileMedia.setVideoDuration((int) Math.round(durationSeconds * 1000D));
		// 与图片一致：元数据没有拍摄时间时，使用客户端传入的文件最后修改时间。
		fileMedia.setShootTime(shootTime != null ? shootTime
				: new Date(lastModifiedDate == null ? System.currentTimeMillis() : lastModifiedDate));
		fileMedia.setGpsLocation(gpsLocation);
	}

	private static String parseVideoLocation(String value) {
		String locationValue = StringUtils.trimToNull(value);
		if (locationValue == null) {
			return null;
		}
		Matcher matcher = ISO_6709_LOCATION_PATTERN.matcher(locationValue);
		if (!matcher.matches()) {
			matcher = DECIMAL_LOCATION_PATTERN.matcher(locationValue);
			if (!matcher.matches()) {
				return null;
			}
		}
		try {
			return ImageUtil.formatGpsLocation(
					Double.parseDouble(matcher.group(1)), Double.parseDouble(matcher.group(2)));
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private static Date parseVideoDate(String value) {
		String dateValue = StringUtils.trimToNull(value);
		if (dateValue == null) {
			return null;
		}
		try {
			return Date.from(Instant.parse(dateValue));
		} catch (DateTimeParseException ignored) {
			// 继续尝试其他视频容器常见格式。
		}
		try {
			String normalizedOffset = dateValue.replaceFirst("([+-]\\d{2})(\\d{2})$", "$1:$2");
			return Date.from(OffsetDateTime.parse(normalizedOffset, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant());
		} catch (DateTimeParseException ignored) {
			// 无时区元数据与图片 EXIF 一样按服务器本地时区解释。
		}
		try {
			String normalized = dateValue.replace(' ', 'T');
			LocalDateTime localDateTime = LocalDateTime.parse(normalized, DateTimeFormatter.ISO_LOCAL_DATE_TIME);
			return Date.from(localDateTime.atZone(ZoneId.systemDefault()).toInstant());
		} catch (DateTimeParseException ignored) {
			return null;
		}
	}

	// ffmpeg能解析的格式：（asx，asf，mpg，wmv，3gp，mp4，mov，avi，flv等）
	public static void convertToMp4(String[] paths) {

		List<String> command = buildVideoConvertCommand(paths);
		executeCommand(command, "视频转码");
		// mp4格式文件转码后处理(将moov atom元数据移动到视频文件最前面，使视频能边缓存边播放)
		qtFaststart(paths[1], paths[2]);
	}

	static List<String> buildVideoConvertCommand(String[] paths) {
		List<String> command = new ArrayList<>();
		command.add(isLinux() ? FFMPEG_PATH_OF_LINUX : FFMPEG_PATH_OF_WINDOWS);
		command.add("-y");
		command.add("-i");
		command.add(paths[0]);
		// 约束尺寸、帧率、色深和采样格式，兼容小程序使用的移动端硬件解码器。
		command.add("-vf");
		command.add("scale=w='min(960,iw)':h='min(1280,ih)':force_original_aspect_ratio=decrease:"
				+ "force_divisible_by=2,fps=30");
		command.add("-c:v");
		command.add("libx264");
		command.add("-pix_fmt");
		command.add("yuv420p");
		command.add("-profile:v");
		command.add("main");
		command.add("-level:v");
		command.add("4.1");
		command.add("-preset");
		command.add("medium");
		command.add("-crf");
		command.add("23");
		command.add("-c:a");
		command.add("aac");
		command.add("-b:a");
		command.add("128k");
		command.add("-ac");
		command.add("2");
		command.add("-ar");
		command.add("44100");
		command.add(paths[1]);
		return command;
	}
	public static void qtFaststart(String inputPath, String outPath){
		
		List<String> command = new ArrayList<String>();
		//mp4格式文件转码后处理命令：qt-faststart 1.mp4 1_1.mp4
		if(isLinux()){
			command.add(QT_FASTSTART_PATH_OF_LINUX);
		}else {
			command.add(QT_FASTSTART_PATH_OF_WINDOWS);
		}
		command.add(inputPath);
		command.add(outPath);
		executeCommand(command, "MP4 faststart处理");
	}
	/**
	 * 降低MP3码率
	 */
	public static void lowKmps(String[] paths){
		
		List<String> command = new ArrayList<String>();
		// 转码命令：ffmpeg -i source.mp3 -vn -ar 44100 -ac 2 -ab 128 -f mp3 output.mp3 
		if(isLinux()){
			command.add(FFMPEG_PATH_OF_LINUX);
		}else {
			command.add(FFMPEG_PATH_OF_WINDOWS);
		}
		command.add("-y");
		command.add("-i");
		command.add(paths[0]);
		command.add("-vn");
		command.add("-ar");
		command.add("44100");
		command.add("-ac");
		command.add("2");
		command.add("-ab");
		command.add("128k");
		command.add("-f");
		command.add("mp3");
		command.add(paths[1]);
		executeCommand(command, "音频转码");
	}

	/**
	 * 获取视频缩率图
	 * @param videoPath
	 * @param thumbnailPath
	 * @param duration
	 */
	public static void thumbnail(String videoPath, String thumbnailPath, Long duration){
		executeCommand(buildVideoThumbnailCommand(videoPath, thumbnailPath, duration), "视频缩略图生成");
	}

	static List<String> buildVideoThumbnailCommand(String videoPath, String thumbnailPath, Long duration) {
		List<String> command = new ArrayList<>();
		if(isLinux()){
			command.add(FFMPEG_PATH_OF_LINUX);
		}else {
			command.add(FFMPEG_PATH_OF_WINDOWS);
		}
		command.add("-ss");
		if (duration >= 2000L) {
			command.add("2");
		} else {
			command.add("0");
		}
		command.add("-i");
		command.add(videoPath);
		command.add("-vf");
		command.add("scale=w='min(400,iw)':h='min(400,ih)':force_original_aspect_ratio=decrease:"
				+ "force_divisible_by=2");
		command.add("-f");
		command.add("image2");
		command.add("-y");
		command.add("-frames:v");
		command.add("1");
		command.add("-q:v");
		command.add("4");
		command.add(thumbnailPath);
		return command;
	}
}

//判断转码以及mp4格式文件转码后处理是否完成，没完成之前线程会一直被阻塞
class ProcessOutputCollector extends Thread {

	private final java.io.InputStream inputStream;
	private final StringBuilder output = new StringBuilder();

	ProcessOutputCollector(java.io.InputStream inputStream) {
		this.inputStream = inputStream;
	}

	@Override
	public void run() {
		try (BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
			char[] buffer = new char[1024];
			int length;
			while ((length = reader.read(buffer)) != -1) {
				int remaining = ConvertVideoUtil.PROCESS_OUTPUT_MAX_CHARS - output.length();
				if (remaining > 0) {
					output.append(buffer, 0, Math.min(length, remaining));
				}
			}
		} catch (IOException ignored) {
			// 进程被强制终止时输出流可能关闭，调用方会报告进程超时或退出码。
		}
	}

	String getOutput() {
		return output.toString();
	}
}
