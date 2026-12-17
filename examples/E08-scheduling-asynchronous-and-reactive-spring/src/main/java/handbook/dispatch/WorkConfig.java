package handbook.dispatch;

import java.util.concurrent.ThreadPoolExecutor;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.*;
import org.springframework.scheduling.concurrent.*;

@Configuration(proxyBeanMethods = false)
@EnableAsync
@EnableScheduling
public class WorkConfig {
    @Bean
    ThreadPoolTaskExecutor dispatchPool() {
        var pool = new ThreadPoolTaskExecutor();
        pool.setThreadNamePrefix("dispatch-");
        pool.setCorePoolSize(1);
        pool.setMaxPoolSize(1);
        pool.setQueueCapacity(1);
        pool.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        pool.setAwaitTerminationSeconds(5);
        return pool;
    }

    @Bean
    ThreadPoolTaskScheduler taskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("tick-");
        return scheduler;
    }
}
