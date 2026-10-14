package com.selfhealing.cicd.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

@Configuration
@EnableConfigurationProperties(GithubProperties.class)
public class GithubConfig {

    @Configuration
    static class RestClientConfig {

        @org.springframework.context.annotation.Bean
        RestClient githubRestClient(RestClient.Builder builder) {
            return builder.baseUrl("https://api.github.com").build();
        }
    }
}
