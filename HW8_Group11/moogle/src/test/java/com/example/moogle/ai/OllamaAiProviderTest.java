package com.example.moogle.ai;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import com.example.moogle.ai.AiOverviewModels.Source;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class OllamaAiProviderTest {
    @Test void sendsOneLocalRequestAndParsesStructuredReply() throws Exception {
        var client = new RestTemplate();
        var server = MockRestServiceServer.bindTo(client).build();
        server.expect(requestTo("http://127.0.0.1:11434/api/chat"))
                .andExpect(method(org.springframework.http.HttpMethod.POST))
                .andExpect(content().json("{\"model\":\"test\",\"stream\":false,\"format\":{\"type\":\"object\"},\"keep_alive\":\"20m\",\"options\":{\"num_predict\":420,\"num_ctx\":4096}}"))
                .andRespond(withSuccess("{\"message\":{\"content\":\"{\\\"sections\\\":[]}\"}}", MediaType.APPLICATION_JSON));
        var provider = new OllamaAiProvider("test", client);
        assertEquals(List.of(), provider.generate("music", List.of(new Source(1,"title","https://example.com","description"))).get("sections"));
        server.verify();
    }
    @Test void malformedContentReturnsEmptyMap() throws Exception {
        var client = new RestTemplate();
        var server = MockRestServiceServer.bindTo(client).build();
        server.expect(requestTo("http://127.0.0.1:11434/api/chat"))
                .andRespond(withSuccess("{\"message\":{\"content\":\"not json\"}}", MediaType.APPLICATION_JSON));
        assertTrue(new OllamaAiProvider("test",client).generate("music",List.of()).isEmpty());
        server.verify();
    }
}
