package dev.shopnest;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * One codebase, four process roles chosen by Spring profile:
 *
 * <ul>
 *   <li>{@code migrate} - owns the schema, applies migrations, loads demo data, exits
 *   <li>{@code api} - store, chat, approvals. Cannot send a refund or mark one as paid
 *   <li>{@code worker} - the only process holding the gateway's refund credential
 *   <li>{@code gateway} - a stand-in for the external payment provider
 * </ul>
 */
@SpringBootApplication
public class ShopNestApplication {
  public static void main(String[] args) {
    SpringApplication.run(ShopNestApplication.class, args);
  }
}
