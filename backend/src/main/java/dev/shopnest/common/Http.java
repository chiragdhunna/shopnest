package dev.shopnest.common;

import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

public final class Http {
  private Http() {}

  /** A client with hard deadlines and no redirects or retries. */
  public static RestClient client(String baseUrl, Duration timeout) {
    HttpClient jdk =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(jdk);
    factory.setReadTimeout(timeout);
    return RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
  }
}
