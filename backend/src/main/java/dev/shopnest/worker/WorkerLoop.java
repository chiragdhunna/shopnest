package dev.shopnest.worker;

import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("worker")
class WorkerLoop {
  private final PaymentWorker worker;

  WorkerLoop(PaymentWorker worker) {
    this.worker = worker;
  }

  @Scheduled(fixedDelayString = "${shopnest.worker-poll-ms}")
  void dispatch() {
    worker.dispatch();
    worker.reconcile();
  }
}
