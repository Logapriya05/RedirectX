package com.logapriya.redirectx.link;

import java.time.Duration;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.logapriya.redirectx.auth.CurrentUser;
import com.logapriya.redirectx.common.AppProperties;
import com.logapriya.redirectx.common.RateLimiter;
import com.logapriya.redirectx.link.LinkDtos.CreateLinkRequest;
import com.logapriya.redirectx.link.LinkDtos.LinkResponse;
import com.logapriya.redirectx.link.LinkDtos.PageResponse;
import com.logapriya.redirectx.link.LinkDtos.UpdateLinkRequest;

/** Every endpoint is scoped to the caller from the JWT; there is no owner parameter to tamper with. */
@RestController
@RequestMapping("/api/v1/links")
public class LinkController {

    private final LinkService linkService;
    private final RateLimiter rateLimiter;
    private final AppProperties props;

    public LinkController(LinkService linkService, RateLimiter rateLimiter, AppProperties props) {
        this.linkService = linkService;
        this.rateLimiter = rateLimiter;
        this.props = props;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public LinkResponse create(@Valid @RequestBody CreateLinkRequest req) {
        long user = CurrentUser.id();
        rateLimiter.enforce("link-create", String.valueOf(user), props.rateLimits().linkCreatePerUserPerMinute(), Duration.ofMinutes(1));
        return linkService.create(user, req);
    }

    @GetMapping
    public PageResponse<LinkResponse> list(@RequestParam(defaultValue = "0") int page,
                                           @RequestParam(defaultValue = "20") int size,
                                           @RequestParam(required = false) String status,
                                           @RequestParam(required = false) String sort) {
        return linkService.list(CurrentUser.id(), page, size, status, sort);
    }

    @GetMapping("/{linkId}")
    public LinkResponse get(@PathVariable long linkId) {
        return linkService.get(CurrentUser.id(), linkId);
    }

    @PatchMapping("/{linkId}")
    public LinkResponse update(@PathVariable long linkId, @Valid @RequestBody UpdateLinkRequest req) {
        return linkService.update(CurrentUser.id(), linkId, req);
    }

    @PostMapping("/{linkId}/disable")
    public LinkResponse disable(@PathVariable long linkId) {
        return linkService.disable(CurrentUser.id(), linkId);
    }

    @DeleteMapping("/{linkId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long linkId) {
        linkService.delete(CurrentUser.id(), linkId);
    }
}
