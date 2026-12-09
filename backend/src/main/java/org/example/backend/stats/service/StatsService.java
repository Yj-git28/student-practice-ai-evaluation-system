package org.example.backend.stats.service;

import jakarta.servlet.http.HttpServletRequest;
import org.example.backend.security.LoginUser;
import org.example.backend.stats.dto.BehaviorBatchDTO;
import org.example.backend.stats.dto.BehaviorEventDTO;
import org.example.backend.stats.mapper.StatsMapper;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class StatsService {

    private final StatsMapper statsMapper;

    public StatsService(StatsMapper statsMapper) {
        this.statsMapper = statsMapper;
    }

    public Map<String, Object> teacherOverview(LoginUser user) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("todayVisitorCount", statsMapper.countTodayVisitorsByTeacher(user.getUserId()));
        result.put("todaySubmitCount", statsMapper.countTodaySubmitsByTeacher(user.getUserId()));
        return result;
    }

    public List<Map<String, Object>> teacherStudentSubmits(LoginUser user) {
        return statsMapper.listStudentSubmitsByTeacher(user.getUserId());
    }

    public Map<String, Object> adminOverview(LoginUser user) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("todayVisitorCount", statsMapper.countTodayVisitors());
        result.put("todaySubmitCount", statsMapper.countTodaySubmits());
        result.put("failedApiCount", statsMapper.countTodayFailedApis());
        return result;
    }

    public List<Map<String, Object>> adminStudentSubmits(LoginUser user) {
        return statsMapper.listAllStudentSubmits();
    }

    public List<Map<String, Object>> adminFailedApis(LoginUser user) {
        return statsMapper.listTodayFailedApis();
    }

    /** 批量接收前端行为事件；上报失败不阻断主业务。 */
    public void report(BehaviorBatchDTO batch, LoginUser user, HttpServletRequest request) {
        if (batch == null || batch.getEvents() == null || batch.getEvents().isEmpty()) {
            return;
        }
        String ip = clientIp(request);
        String ua = request.getHeader("User-Agent");
        List<BehaviorEventDTO> events = batch.getEvents();
        for (int i = 0; i < Math.min(events.size(), 50); i++) {
            BehaviorEventDTO event = events.get(i);
            if (event == null || event.getEventName() == null || event.getEventName().isBlank()) {
                continue;
            }
            Long userId = user == null ? null : user.getUserId();
            String username = user == null ? null : user.getUsername();
            String realName = user == null ? null : user.getRealName();
            String roleCode = user == null ? null : user.getRoleCode();
            Long classId = user == null ? null : user.getClassId();
            statsMapper.insertEvent(userId, username, realName, roleCode, classId, ip, ua, event);
        }
    }

    private String clientIp(HttpServletRequest request) {
        if (request == null) return null;
        String ip = request.getHeader("X-Forwarded-For");
        if (ip != null && !ip.isBlank()) {
            int comma = ip.indexOf(',');
            return comma > 0 ? ip.substring(0, comma).trim() : ip.trim();
        }
        return request.getRemoteAddr();
    }
}
