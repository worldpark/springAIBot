package spring.ai.chat.config.elasticsearch;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ElasticSearchConfig {

    @Bean(destroyMethod = "close")
    public ElasticsearchClient elasticsearchClient(){
        return ElasticsearchClient.of(builder -> builder.host("http://localhost:9200"));
    }
}
