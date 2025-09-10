package spring.ai.chat.service;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.json.JsonData;
import jakarta.json.JsonObject;
import jakarta.servlet.http.HttpSession;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.Media;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.image.ImagePrompt;
import org.springframework.ai.image.ImageResponse;
import org.springframework.ai.openai.*;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.openai.api.OpenAiAudioApi;
import org.springframework.ai.openai.audio.speech.SpeechPrompt;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.util.MimeType;
import org.springframework.util.MimeTypeUtils;
import org.springframework.web.multipart.MultipartFile;
import reactor.core.publisher.Flux;
import spring.ai.chat.dto.SourceItem;

import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;


@Service
@Slf4j
public class ChatService {

    private final ChatClient chatClient;

    private final OpenAiImageModel openAiImageModel;

    private final  OpenAiAudioSpeechModel openAiAudioSpeechModel;

    private final EmbeddingModel embeddingModel;
    private final ElasticsearchClient elasticsearchClient;

    private final RrfSearchService rrfSearchService;

    public ChatService(
//            ChatClient.Builder chatClientBuilder,
            ChatClient chatClient,
            OpenAiImageModel openAiImageModel,
            OpenAiAudioSpeechModel openAiAudioSpeechModel,
            EmbeddingModel embeddingModel,
            ElasticsearchClient elasticsearchClient,
            RrfSearchService rrfSearchService
    ) {

//        this.chatClient = chatClientBuilder
//                .defaultOptions(chatOptions)
//                .build();
        this.chatClient = chatClient;
        this.openAiImageModel = openAiImageModel;
        this.openAiAudioSpeechModel = openAiAudioSpeechModel;
        this.embeddingModel = embeddingModel;
        this.elasticsearchClient = elasticsearchClient;
        this.rrfSearchService = rrfSearchService;
    }

    public Flux<String> chatWithAI(String message, HttpSession httpSession){

        MessageWindowChatMemory chatMemory = (MessageWindowChatMemory) httpSession.getAttribute("chatMemory");

        if(chatMemory == null){
            chatMemory = MessageWindowChatMemory.builder()
                    .maxMessages(5)
                    .build();

            httpSession.setAttribute("chatMemory", chatMemory);
        }

        Flux<String> content = chatClient.prompt()
                .advisors(
                        MessageChatMemoryAdvisor.builder(chatMemory)
                                .build()
                )
                .user(message)
                .stream()
                .content()
                .map(str -> str.replace(" ", "\u00A0"));

        return Flux.concat(
                content,
                Flux.just("__END__")
        );
    }

    public String createImage(String message) {

        String systemText = """
                    You are a professional English translator. 
                    Translate all user messages into natural, fluent English, and respond only with the translation.
                """;

        String translatedMessage = chatClient.prompt()
                .system(promptSystemSpec -> promptSystemSpec.text(systemText))
                .user(message)
                .call()
                .content();

        ImageResponse imageResponse = openAiImageModel
                .call(new ImagePrompt(translatedMessage,
                        OpenAiImageOptions.builder()
                                .model("dall-e-2")
                                .N(1)
                                .height(256)
                                .width(256)
                                .build())
                );

        return imageResponse.getResult().getOutput().getUrl();
    }

    public String imageAnalyze(MultipartFile imageFile) {
        String contentType = imageFile.getContentType();
        if (!MimeTypeUtils.IMAGE_PNG_VALUE.equals(contentType) &&
                !MimeTypeUtils.IMAGE_JPEG_VALUE.equals(contentType)) {

            throw new IllegalArgumentException("지원되지 않는 이미지 형식입니다.");
        }

        try {
            Media media = new Media(MimeType.valueOf(contentType), imageFile.getResource());

            String systemText = """
                    Explain what's in the image sent by the user, and answer in Korean.
                    Do not answer except information related to the image.
                """;

            return chatClient.prompt()
                    .user(promptUserSpec -> promptUserSpec
                            .text("What is this")
                            .media(media))
                    .system(systemText)
                    .call()
                    .content();


        } catch (Exception e) {
            throw new RuntimeException("이미지 처리 중 오류가 발생했습니다.", e);
        }
    }

    public ResponseEntity<byte[]> textToSpeech(String message) {

        OpenAiAudioSpeechOptions options = OpenAiAudioSpeechOptions.builder()
                .voice(OpenAiAudioApi.SpeechRequest.Voice.NOVA)
                .speed(1.0f)
                .responseFormat(OpenAiAudioApi.SpeechRequest.AudioResponseFormat.MP3)
                .model(OpenAiAudioApi.TtsModel.TTS_1.value)
                .build();

        SpeechPrompt speechPrompt = new SpeechPrompt(message, options);

        byte[] response = openAiAudioSpeechModel.call(speechPrompt).getResult().getOutput();

        return ResponseEntity
                .ok()
                .header(HttpHeaders.CONTENT_TYPE, "audio/mpeg")
                .body(response);
    }

    public Flux<String> elasticRagBot(String message){

        List<RrfSearchService.SearchRunner> runners = new ArrayList<>();
        runners.add(rrfSearchService.bm25Runner("rag_chunks", "content", message, 50));
        runners.add(rrfSearchService.queryStringRunner(
                "rag_chunks", "content:(" + message + ")", 50));

        float[] output = embeddingModel.embedForResponse(List.of(message))
                .getResults()
                .get(0)
                .getOutput();

        Float[] floats = new Float[output.length];

        List<Float> outputWrap = Arrays.asList(floats);

        runners.add(rrfSearchService.knnRunner(
                "rag_chunks", "embedding", outputWrap, 60, 100));

        for (int i = 0; i < output.length; i++) {
            floats[i] = output[i];
        }

        List<RrfSearchService.RrfHit> fused = new ArrayList<>();

        try {
            fused = rrfSearchService.rrfFuse(runners);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

        List<RrfSearchService.RrfHit> top = fused.stream()
                .limit(8)
                .toList();

        StringBuilder ctx = new StringBuilder();
        List<SourceItem> sourceItemList = new ArrayList<>();

        int sid = 1;

        for (RrfSearchService.RrfHit rrfHit : top) {
            String sidStr = "S" + sid;
            sourceItemList.add(new SourceItem(sidStr, rrfHit.getId(), "rag_chunks"));

            String text = extractText(rrfHit.getSource());

//            if(text.length() > 1200) {
//                text = text.substring(0, 1200) + "...";
//            }

            ctx.append("[").append(sidStr).append("] (index=rag_chunks")
                    .append(", id=").append(rrfHit.getId()).append(")\n")
                    .append(text).append("\n\n");

            sid++;
        }

        String prompt = """
                # QUESTION
                {question}

                # CONTEXT
                {context}

                # TASK
                - Use the CONTEXT to answer the QUESTION.
                """;

        String SystemPrompt = """
                    You are an expert assistant. Use ONLY the supplied CONTEXT to answer. 
                    If the answer isn't in the context, say you don't know.
                    Be concise and accurate.
                """;

        String finalPrompt = prompt
                .replace("{question}", message)
                .replace("{context}", ctx.toString());



        return chatClient.prompt(new Prompt(
                List.of(
                        new SystemMessage(SystemPrompt),
                        new UserMessage(finalPrompt)
                )))
                .stream()
                .content()
                .map(str -> str.replace(" ", "\u00A0"));

    }

    @SuppressWarnings("unchecked")
    private String extractText(Map<String, Object> src) {
        for (String key : List.of("content", "body", "text", "full_text", "description")) {
            Object v = src.get(key);
            if (v instanceof String str && !str.isBlank()) return str;
        }

        return src.entrySet().stream()
                .map(e -> e.getKey() + ": " + String.valueOf(e.getValue()))
                .collect(Collectors.joining("\n"));
    }

    public Flux<String> ragBot(String message) {

        String prompt = """
                You are an assistant for question-answering tasks.
                Use the following pieces of retrieved context to answer the question.
                If you don't know the answer, just say that you don.t know.
                Answer in Korean.
            
                #Question:
                {message}
            
                #Context :
                {documents}
                """;

        Flux<String> content = chatClient.prompt()
                .user(promptUserSpec -> promptUserSpec.text(prompt)
                        .param("message", message)
                        .param("documents", findSimilarData(message)))
                .stream()
                .content()
                .map(str -> str.replace(" ", "\u00A0"));

        return Flux.concat(
                content,
                Flux.just("__END__")
        );
    }

    private String findSimilarData(String question) {

        int foundWordCount = 3;
        int candidateCount = 5;

        float[] output = embeddingModel.embedForResponse(List.of(question))
                .getResults()
                .get(0)
                .getOutput();

        Float[] floats = new Float[output.length];

        for (int i = 0; i < output.length; i++) {
            floats[i] = output[i];
        }

        List<Float> outputWrap = Arrays.asList(floats);

        SearchRequest searchRequest = SearchRequest.of(builder -> builder
                .index("rag_chunks")
                .knn(knn -> knn.field("embedding").queryVector(outputWrap)
                        .k(foundWordCount)
                        .numCandidates(candidateCount))
                .query(query -> query.match(match -> match.field("content")
                        .query(question)))
                .rank(rank -> rank.rrf(rrf -> rrf.rankWindowSize(100L).rankConstant(60L)))
                .source(src -> src.filter(filter ->
                        filter.excludes("chunk_id", "content", "source", "page")))
        );

        try{
            SearchResponse<JsonData> search = elasticsearchClient.search(searchRequest, JsonData.class);

            List<Map<String, Object>> maps = search.hits()
                    .hits().stream()
                    .limit(foundWordCount)
                    .map(jsonDataHit -> {
                        JsonObject jsonObject = jsonDataHit.source().toJson().asJsonObject();

                        Map<String, Object> map = new HashMap<>();
                        map.put("chunk_id", jsonObject.getString("chunk_id"));
                        map.put("content", jsonObject.getString("content"));
                        map.put("source", jsonObject.getString("source"));
                        map.put("page", jsonObject.getString("page"));
                        map.put("score", jsonDataHit.score());

                        return map;
                    }).toList();

        } catch (IOException e) {
            throw new RuntimeException(e);
        }

        return "";
    }
}
