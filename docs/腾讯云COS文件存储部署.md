# 腾讯云 COS 文件存储部署

> 适用版本：后端新增 `storage/` 包，`pom.xml` 引入 `com.qcloud:cos_api:5.6.247`。
> 代码层面已经完成，本文档只讲"如何在腾讯云控制台把桶建好、把配置填上、验证通过"。

## 一、方案说明

| 项目 | 内容 |
|---|---|
| 上传方式 | **服务器中转**：浏览器 → 后端 `/api/result/submit` → COS SDK 上传。密钥只存在后端，前端不接触 COS |
| 存储桶权限 | **私有读写**（推荐）。文件通过后端 `/api/result/{id}/file` 鉴权后下载，教师/学生/管理员按归属放行 |
| 跨域（CORS） | **不需要配置**。浏览器不直接请求 COS 域名 |
| 存储键规则 | `training/{yyyyMM}/{uuid}.{后缀}`，直接写入 `train_result.file_path` |
| 切换开关 | `app.storage.type=local` 或 `cos`，改配置重启即可，不用改代码 |
| 历史数据 | 切换前提交的本地 `uploads/` 文件仍可正常读取与下载（优先读本地，没有再读 COS） |

## 二、控制台操作（约 10 分钟）

### 1. 开通 COS 并创建存储桶

1. 登录腾讯云控制台 → 搜索「**对象存储**」→ 首次进入点「开通」（按量计费，有免费额度）。
2. 左侧「**存储桶列表**」→「**创建存储桶**」，按下表填写：

   | 项 | 建议值 | 说明 |
   |---|---|---|
   | 名称 | `training-eval` | 最终桶名会自动拼上 APPID，变成 `training-eval-125xxxxxxx`，**配置里要填完整名称** |
   | 地域 | `成都`（西南地区）或与云服务器同地域 | 地域代码见下方配置项 `region` |
   | 访问权限 | **私有读写** | 不要选"公有读"，学生成果文件不应能被匿名下载 |
   | 多 AZ | 关闭 | 容灾可选，实训项目没必要，且更贵 |
   | 版本控制 / 日志 / 标签 | 全部关闭 | 同上 |

3. 记下桶的完整名称和地域。

### 2. 创建 API 密钥（推荐子账号，最小权限）

**方式 A：直接用主账号密钥（最快，适合本地调试）**

控制台 → 右上角头像 → 「**访问管理**」→ 左侧「**API 密钥管理**」→ 「新建密钥」→ 记下 `SecretId` 和 `SecretKey`。
（页面会提示主账号密钥风险，正式部署请用方式 B。）

**方式 B：子用户 + 只授予 COS 读写权限（推荐正式环境）**

1. 「访问管理」→「**用户**」→「**新建用户**」→ 选「自定义创建」→ 类型选「**可访问资源并接收消息**」。
2. 用户名填 `cos-uploader`，访问方式勾选「**编程访问**」。
3. 权限：直接选策略 `**QcloudCOSDataReadWrite**`（对象存储 COS 读写访问权限）。
4. 创建完成后页面会显示该子用户的 `SecretId` / `SecretKey`，**只显示一次，立刻复制保存**。

### 3. 填写后端配置

打开 `backend/src/main/resources/application-local.properties`（已 gitignore，不会提交），找到 COS 段，改成：

```properties
app.storage.type=cos
app.storage.cos.secret-id=AKIDxxxxxxxxxxxxxxxxxxxxxxxxxxxx
app.storage.cos.secret-key=xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx
app.storage.cos.bucket=training-eval-1250000000
app.storage.cos.region=ap-chengdu
```

- `bucket` 必须是**带 APPID 后缀**的完整名称，与控制台存储桶列表显示的一致。
- `region` 常用取值：成都 `ap-chengdu`、广州 `ap-guangzhou`、上海 `ap-shanghai`、北京 `ap-beijing`。

> 服务器部署如果不想用 local 配置文件，也可以改用环境变量：`STORAGE_TYPE=cos`、`COS_SECRET_ID`、`COS_SECRET_KEY`、`COS_BUCKET`、`COS_REGION`，效果相同。

## 三、启动与验证

### 1. 启动后端

IDEA 中直接运行 `BackendApplication`，或命令行：

```powershell
cd D:\Group10SE\student-practice-ai-evaluation-system\backend
.\mvnw.cmd spring-boot:run
```

启动日志应出现：

```
COS 存储已初始化 bucket=training-eval-1250000000 region=ap-chengdu
```

若配置缺失，会直接启动失败并提示 `已启用 COS 存储，但配置项 app.storage.cos.xxx 为空`。

### 2. 端到端验证

1. 前端以学生账号登录 → 「实训成果提交」→ 选任务、选一个 PDF → 提交。
2. 提示"提交成功，AI 初评已入队"后，到腾讯云控制台 → 存储桶 → 「文件列表」，应能看到 `training/202612/xxxxxxxx.pdf`。
3. 几秒后前端轮询到 AI 分数（消费者已从 COS 读回文件算出摘要）。
4. 教师账号登录 → 「学生实训成果AI复核打分」→ 点「下载文件」，应下载到原始文件名的文件。
5. 学生账号在「我的提交记录」点「下载」，只能下载自己的。

### 3. 常见报错对照

| 现象 / 错误码 | 原因 | 处理 |
|---|---|---|
| `NoSuchBucket` | bucket 名写错（漏了 APPID 后缀） | 复制控制台里的完整桶名 |
| `SignatureDoesNotMatch` | SecretKey 复制错或多了空格 | 重新复制，properties 里值不要加引号 |
| `AccessDenied` / 403 | 子账号没有该桶权限 | 给子用户加 `QcloudCOSDataReadWrite` 策略，或检查桶名是否属于同一账号 |
| `PermanentRedirect` / 地域错误 | region 与桶实际地域不一致 | 对照控制台桶详情页的"地域"字段 |
| 启动即报"配置项为空" | `type=cos` 但四项没填齐 | 补齐配置 |
| 提交时报"连接腾讯云 COS 失败" | 服务器出网被限制 / 超时 | 检查安全组出站规则；可调大 `app.storage.cos.socket-timeout-ms` |

## 四、回到本地模式（答辩切换）

把 `app.storage.type` 改回 `local` 重启即可，代码零改动。本地模式文件落在 `backend/uploads/training/yyyyMM/`。

## 五、费用与后续建议

- 计费项：存储容量（约 0.1 元/GB/月）、上行流量免费、下行流量约 0.5 元/GB、请求次数极少量。实训项目每月通常在 1 元以内。
- 建议：在存储桶「**生命周期**」里添加规则"180 天后删除"或"转为归档存储"，避免毕设结束后持续计费。
- 如果以后想让前端**直传** COS（减轻服务器带宽压力），需要：桶开启 CORS、后端改用临时密钥（STS）或预签名 URL，`CosFileStorage.presignedUrl()` 已预留。
