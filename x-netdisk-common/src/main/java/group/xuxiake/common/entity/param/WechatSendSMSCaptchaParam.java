package group.xuxiake.common.entity.param;

import lombok.Data;

@Data
public class WechatSendSMSCaptchaParam extends WechatEncryptionParam {
    private String phone;

    /** 图形验证码校验成功后签发的一次性凭证。 */
    private String captchaTicket;
}
