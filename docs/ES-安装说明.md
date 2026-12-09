# Elasticsearch 安装说明（第 10 组 · D 盘）

## 版本与位置
- 版本：Elasticsearch **8.8.1**（Windows x86_64 免安装 zip）
- 安装目录：`D:\Group10SE\es\elasticsearch-8.8.1`
- 下载来源：华为云镜像 `https://mirrors.huaweicloud.com/elasticsearch/8.8.1/elasticsearch-8.8.1-windows-x86_64.zip`
（官方 artifacts.elastic.co 在本机只有 40~75KB/s，372MB 要下两小时；华为镜像实测 700KB/s 左右，5 分钟下完）
- 安装包已做 SHA512 校验，与镜像站 .sha512 文件一致

## 中文分词插件
- `analysis-smartcn` 8.8.1（官方插件，3.5MB）
- 安装命令：`bin\elasticsearch-plugin.bat install --batch file:///D:/Group10SE/es/analysis-smartcn-8.8.1.zip`

## 关键配置（config\elasticsearch.yml 末尾）
```
cluster.name: group10-search
node.name: node-1
discovery.type: single-node
network.host: 127.0.0.1
http.port: 9200
xpack.security.enabled: false
xpack.security.enrollment.enabled: false
xpack.ml.enabled: false
```
- 堆内存固定 1GB：`config\jvm.options.d\heap.options`（`-Xms1g` / `-Xmx1g`）
- 关闭 security 是为了课设演示免登录；生产环境必须开启

## 启动 / 自检
- 启动：双击 `D:\Group10SE\es\start-es.bat`（窗口不要关，Ctrl+C 停止）
- 自检：双击 `D:\Group10SE\es\check-es.bat`，会打印节点信息、文档数、中文分词结果、插件列表
- 浏览器验证：http://127.0.0.1:9200

## 目录说明
- `elasticsearch-8.8.1\`：ES 本体
- `elasticsearch-8.8.1.zip`：安装包（372.8MB，可删；队友重装可直接用）
- `analysis-smartcn-8.8.1.zip`：分词插件包
- `verify\`：验证用的 mapping、示例文档、查询语句
- `logs\es-out.log`：启动日志（排查启动失败先看这里）
