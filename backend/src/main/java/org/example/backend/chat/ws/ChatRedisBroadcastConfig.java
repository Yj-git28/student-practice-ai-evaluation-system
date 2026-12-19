package org.example.backend.chat.ws;

import org.example.backend.chat.service.RedisChatBroadcaster;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * 注册 Redis 广播监听容器：本实例启动后即订阅群聊广播频道。
 */
@Configuration
public class ChatRedisBroadcastConfig {

    @Bean
    public RedisMessageListenerContainer chatBroadcastContainer(RedisConnectionFactory connectionFactory,
                                                                ChatBroadcastSubscriber subscriber) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(subscriber, new ChannelTopic(RedisChatBroadcaster.CHANNEL));
        return container;
    }
}
