package nl.delivery.order.config;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.time.Duration;
import nl.delivery.order.service.InvalidPricingResponseException;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

@Configuration
public class PricingResilienceConfiguration {
  @Bean
  public CircuitBreaker pricingCircuitBreaker() {
    var config =
        CircuitBreakerConfig.custom()
            .slidingWindowSize(20)
            .minimumNumberOfCalls(10)
            .failureRateThreshold(50)
            .waitDurationInOpenState(Duration.ofSeconds(10))
            .permittedNumberOfCallsInHalfOpenState(3)
            .ignoreException(exception -> exception instanceof HttpClientErrorException)
            .recordException(
                exception ->
                    exception instanceof RestClientException
                        || exception instanceof InvalidPricingResponseException)
            .build();
    var breaker = CircuitBreaker.of("pricing", config);
    var log = LoggerFactory.getLogger(PricingResilienceConfiguration.class);
    breaker
        .getEventPublisher()
        .onStateTransition(
            event ->
                log.atInfo()
                    .addKeyValue("event", "pricing_circuit_state_changed")
                    .addKeyValue("transition", event.getStateTransition().toString())
                    .log("Pricing circuit changed state"));
    return breaker;
  }

  @Bean
  public Retry pricingRetry() {
    var config =
        RetryConfig.custom()
            .maxAttempts(2)
            .intervalFunction(IntervalFunction.ofRandomized(150, 1.0 / 3.0))
            .retryOnException(PricingResilienceConfiguration::isRetryable)
            .build();
    var retry = Retry.of("pricing", config);
    var log = LoggerFactory.getLogger(PricingResilienceConfiguration.class);
    retry
        .getEventPublisher()
        .onRetry(
            event ->
                log.atWarn()
                    .addKeyValue("event", "pricing_retry")
                    .addKeyValue("attempt", event.getNumberOfRetryAttempts() + 1)
                    .log("Retrying pricing evaluation"));
    return retry;
  }

  private static boolean isRetryable(Throwable exception) {
    if (exception instanceof HttpServerErrorException error) {
      int status = error.getStatusCode().value();
      return status == 502 || status == 503 || status == 504;
    }
    if (!(exception instanceof ResourceAccessException)) return false;
    for (Throwable cause = exception.getCause();
        cause != null && cause != cause.getCause();
        cause = cause.getCause()) {
      if (cause instanceof ConnectException || cause instanceof HttpConnectTimeoutException)
        return true;
    }
    return false;
  }
}
