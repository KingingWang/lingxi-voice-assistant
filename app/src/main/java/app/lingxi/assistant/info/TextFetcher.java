package app.lingxi.assistant.info;

import java.io.IOException;

import app.lingxi.assistant.llm.CancelToken;

/** Small GET boundary shared by the direct weather, location and news services. */
public interface TextFetcher {
    String get(String url, CancelToken token, long timeoutMs) throws IOException;
}
