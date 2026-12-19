package com.aicoach.backend.controller;

import com.aicoach.backend.service.ProblemJobs;
import com.aicoach.backend.service.ProblemJobs.Ticket;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@ConditionalOnProperty(name="aicoach.queue.enabled", havingValue="true")
public class ProblemJobsController {
    private static final String PERSONAL = "/api/learning/personalized-problems/jobs/{key}";
    private static final String ADMIN = "/api/admin/problems/jobs/{key}";
    private final ProblemJobs jobs;

    public ProblemJobsController(ProblemJobs jobs) { this.jobs = jobs; }

    private long owner(Long user) {
        if (user == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return user;
    }

    @GetMapping(PERSONAL)
    Ticket personal(@SessionAttribute(value="USER_ID", required=false) Long user, @PathVariable String key) {
        return jobs.get(owner(user), false, key);
    }

    @PostMapping(PERSONAL + "/cancel")
    Ticket cancelPersonal(@SessionAttribute(value="USER_ID", required=false) Long user, @PathVariable String key) {
        return jobs.cancel(owner(user), false, key);
    }

    @GetMapping(ADMIN)
    Ticket admin(@SessionAttribute("USER_ID") Long user, @PathVariable String key) {
        return jobs.get(owner(user), true, key);
    }

    @PostMapping(ADMIN + "/cancel")
    Ticket cancelAdmin(@SessionAttribute("USER_ID") Long user, @PathVariable String key) {
        return jobs.cancel(owner(user), true, key);
    }
}
