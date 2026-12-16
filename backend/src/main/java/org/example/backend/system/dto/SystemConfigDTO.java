package org.example.backend.system.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 系统参数配置入参：allowSuffix 逗号分隔，如 pdf,doc,docx,jpg,png。
 *
 * 安全验收点④：字段校验注解。saveConfig 标了 {@code @DecryptParams}，
 * 请求体先由 RequestBodyAdvice 解密还原成 JSON，再由这里的 @Valid 约束校验，
 * 因此"解密"和"校验"是先后关系 —— 加密报文里的非法参数一样会被拦下。
 */
public class SystemConfigDTO {

    @Pattern(regexp = "cloud|local", message = "模型模式只能是 cloud 或 local")
    private String modelMode;

    /** 允许为空串（表示清空）；掩码值 sk-**** 由 Service 识别为"未改动" */
    @Size(max = 512, message = "API Key 长度不能超过 512")
    private String apiKey;

    @Min(value = 1, message = "单文件大小上限至少 1MB")
    @Max(value = 200, message = "单文件大小上限不能超过 200MB")
    private Integer maxFileSize;

    @Size(max = 200, message = "允许后缀列表过长")
    private String allowSuffix;

    public String getModelMode() { return modelMode; }
    public void setModelMode(String modelMode) { this.modelMode = modelMode; }

    public String getApiKey() { return apiKey; }
    public void setApiKey(String apiKey) { this.apiKey = apiKey; }

    public Integer getMaxFileSize() { return maxFileSize; }
    public void setMaxFileSize(Integer maxFileSize) { this.maxFileSize = maxFileSize; }

    public String getAllowSuffix() { return allowSuffix; }
    public void setAllowSuffix(String allowSuffix) { this.allowSuffix = allowSuffix; }
}
