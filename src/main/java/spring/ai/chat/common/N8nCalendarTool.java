package spring.ai.chat.common;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import spring.ai.chat.dto.request.CreateCalenderRequest;

@Component
public class N8nCalendarTool {

    private final WebClient n8n;

    public N8nCalendarTool(@Value("${app.n8n.webhook-url}") String webhookUrl) {
        this.n8n = WebClient.builder().baseUrl(webhookUrl).build();
    }

    @Tool(name = "create_calendar_event",
            description = "Create a Google Calendar event via n8n. All times must be RFC3339. Default timezone Asia/Seoul if missing. " +
                    "Not empty title and description and start and end and location")
    public String createCalendarEvent(CreateCalenderRequest request){
        String timezone =
                (request.timezone() == null || request.timezone().isBlank()) ? "Asia/Seoul" : request.timezone();

        String response = n8n.post()
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new CreateCalenderRequest(
                        request.title(),
                        request.description(),
                        request.start(),
                        request.end(),
                        timezone,
                        request.location()
                ))
                .retrieve()
                .bodyToMono(String.class)
                .block();

        return response != null ? response : "OK";
    }
}
