FROM docker.elastic.co/elasticsearch/elasticsearch:8.8.1

# 预装中文分词插件，与本机 ES 保持一致
RUN bin/elasticsearch-plugin install --batch analysis-smartcn
