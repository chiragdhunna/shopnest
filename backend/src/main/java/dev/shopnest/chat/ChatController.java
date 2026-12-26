package dev.shopnest.chat;

import dev.shopnest.auth.Customer;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("api")
class ChatController {
  private final ChatService chat;

  ChatController(ChatService chat) {
    this.chat = chat;
  }

  @PostMapping("/api/chat")
  ChatService.Reply turn(@AuthenticationPrincipal Customer customer, @RequestBody ChatService.Turn turn) {
    return chat.turn(customer, turn);
  }
}
