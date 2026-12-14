package group.xuxiake.common.util;

import java.util.Random;

/**
 * 默认用户昵称生成器。
 */
public final class NicknameGenerator {

    private static final String DEFAULT_AVATAR_PATH = "/assets/default-avatars/";

    private static final String[] ADJECTIVES = {
            "快乐", "阳光", "可爱", "聪明",
            "勇敢", "活泼", "温柔", "开心"
    };

    private static final String[] NOUNS = {
            "小熊", "小兔", "小鹿", "星星",
            "月亮", "鲸鱼", "海豚", "小猫"
    };

    private static final String[] AVATAR_FILE_NAMES = {
            "avatar_bear.jpg", "avatar_rabbit.jpg", "avatar_deer.jpg", "avatar_star.jpg",
            "avatar_moon.jpg", "avatar_whale.jpg", "avatar_dolphin.jpg", "avatar_cat.jpg"
    };

    private static final Random RANDOM = new Random();

    private NicknameGenerator() {
    }

    public static String generate() {
        return generateProfile(null).getNickname();
    }

    /**
     * 使用同一个名词索引生成昵称和默认头像，避免两次随机造成错配。
     */
    public static GeneratedProfile generateProfile(String publicServerHost) {
        return generateProfile(publicServerHost, null);
    }

    public static GeneratedProfile generateProfile(String publicServerHost, String contextPath) {
        String adjective = ADJECTIVES[RANDOM.nextInt(ADJECTIVES.length)];
        int nounIndex = RANDOM.nextInt(NOUNS.length);
        String noun = NOUNS[nounIndex];
        int number = RANDOM.nextInt(10000);
        String nickname = adjective + noun + String.format("%04d", number);
        String serverHost = normalizeServerHost(publicServerHost);
        String normalizedContextPath = normalizeContextPath(contextPath);
        if (!normalizedContextPath.isEmpty() && serverHost.endsWith(normalizedContextPath)) {
            normalizedContextPath = "";
        }
        String avatarUrl = serverHost + normalizedContextPath
                + DEFAULT_AVATAR_PATH + AVATAR_FILE_NAMES[nounIndex];
        return new GeneratedProfile(nickname, avatarUrl);
    }

    private static String normalizeServerHost(String publicServerHost) {
        if (publicServerHost == null) {
            return "";
        }
        String normalized = publicServerHost.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private static String normalizeContextPath(String contextPath) {
        if (contextPath == null) {
            return "";
        }
        String normalized = contextPath.trim();
        if (normalized.isEmpty() || "/".equals(normalized)) {
            return "";
        }
        if (!normalized.startsWith("/")) {
            normalized = "/" + normalized;
        }
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    public static final class GeneratedProfile {

        private final String nickname;
        private final String avatarUrl;

        private GeneratedProfile(String nickname, String avatarUrl) {
            this.nickname = nickname;
            this.avatarUrl = avatarUrl;
        }

        public String getNickname() {
            return nickname;
        }

        public String getAvatarUrl() {
            return avatarUrl;
        }
    }
}
