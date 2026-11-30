package dev.tracemind.common.eventpipe;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;

/** Reports exceptions no handler turned into a response (they become 500s), then rethrows them unchanged. */
public class EventPipeCaptureFilter extends OncePerRequestFilter {

    private final EventPipeReporter reporter;

    public EventPipeCaptureFilter(EventPipeReporter reporter) {
        this.reporter = reporter;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            chain.doFilter(request, response);
        } catch (ServletException | IOException | RuntimeException e) {
            Throwable cause = e instanceof ServletException && e.getCause() != null ? e.getCause() : e;
            reporter.capture(cause, request, false, "servlet");
            throw e;
        }
    }
}
