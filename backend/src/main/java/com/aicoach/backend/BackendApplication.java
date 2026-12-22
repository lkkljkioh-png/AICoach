package com.aicoach.backend;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class BackendApplication {

	public static void main(String[] args) {
		var app = new SpringApplication(BackendApplication.class);
        app.addInitializers(context -> {
            var env = context.getEnvironment();
            if (env.matchesProfiles("prod")) Production.validate(env);
        });
        app.run(args);
	}

}
