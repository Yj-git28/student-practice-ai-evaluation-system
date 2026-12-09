package org.example.backend.schedule.service;

import org.example.backend.auth.service.EmailSender;
import org.example.backend.schedule.mapper.NoticeMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Map;

/**
 * 通知双写服务：站内信 + 邮件预留通道。
 *
 * - 站内信写 sys_notice，是主通道，落库失败抛出由调度器记失败重试；
 * - 邮件为预留通道：未配 SMTP 时落日志，配置齐全时真实发送；
 *   邮件失败只记 warn，不阻断站内信主流程。
 */
@Service
public class NoticeService {

    private static final Logger log = LoggerFactory.getLogger(NoticeService.class);

    private final NoticeMapper noticeMapper;
    private final EmailSender emailSender;

    public NoticeService(NoticeMapper noticeMapper, EmailSender emailSender) {
        this.noticeMapper = noticeMapper;
        this.emailSender = emailSender;
    }

    /**
     * 双写一条通知。
     *
     * @param userId      接收人
     * @param noticeType  通知类型（DEADLINE_REMIND / OVERDUE_STUDENT / OVERDUE_TEACHER）
     * @param trainingId  关联实训，可为空
     * @param title       标题
     * @param content     正文
     * @param email       接收人邮箱，为空则跳过邮件通道
     */
    public void notify(Long userId, String noticeType, Long trainingId,
                       String title, String content, String email) {
        // 1. 站内信落库（主通道）
        noticeMapper.insert(userId, noticeType, trainingId, title, content);

        // 2. 邮件双写（预留通道）：失败不阻断站内信
        //    当前项目 EmailSender 只提供验证码模板的 send(email, code)，
        //    这里把标题并入正文复用该通道；如需独立邮件模板再扩展 EmailSender。
        if (StringUtils.hasText(email)) {
            try {
                emailSender.send(email, title + "：" + content);
            } catch (Exception e) {
                log.warn("通知邮件发送失败 userId={} type={} : {}", userId, noticeType, e.toString());
            }
        }
    }

    public List<Map<String, Object>> listMine(Long userId) {
        return noticeMapper.listByUser(userId);
    }

    public int unreadCount(Long userId) {
        return noticeMapper.unreadCount(userId);
    }

    public void markRead(Long noticeId, Long userId) {
        noticeMapper.markRead(noticeId, userId);
    }
}
