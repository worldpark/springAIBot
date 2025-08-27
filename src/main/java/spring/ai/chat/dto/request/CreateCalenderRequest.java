package spring.ai.chat.dto.request;

import com.fasterxml.jackson.annotation.*;

@JsonIgnoreProperties(ignoreUnknown = true)
public record CreateCalenderRequest(
        @JsonProperty("title")
        @JsonAlias({"eventTitle","name"})
        String title,

        @JsonProperty("description")
        @JsonAlias({"eventDescription","summary"})
        String description,
        CalendarDateTime start,
        CalendarDateTime end,

        @JsonPropertyDescription("IANA TZ, default Asia/Seoul")
        String timezone,
        String location
) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CalendarDateTime(
            @JsonAlias({"dateTime","datetime"}) String dateTime,
            @JsonAlias({"timeZone","timezone","tz"}) String timeZone
    ) {
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        public static CalendarDateTime fromString(String value) {
            if (value == null) return null;
            return new CalendarDateTime(value, null);
        }
    }
}


