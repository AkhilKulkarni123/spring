package com.open.spring.mvc.generator;

import org.springframework.boot.SpringApplication;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.open.spring.mvc.aiconnections.AiGradingRouter;
import com.open.spring.mvc.aiconnections.AiPrompt;

import lombok.Data;
import lombok.RequiredArgsConstructor;

@RestController // Defines this class as a RESTful controller
@RequestMapping("/generate") // Base URL path for this controller
@CrossOrigin(origins = "*") // Enables cross-origin requests from any domain
@RequiredArgsConstructor
public class Generator {

    private final AiGradingRouter router;

    public static void main(String[] args) {
        SpringApplication.run(Generator.class, args);
    }

    @PostMapping("/question")
    public ResponseEntity<String> generateQuestion(@RequestBody UserRequest userRequest) {
        return ResponseEntity.ok(router.generateForCurrentUser(AiPrompt.text(createPrompt(userRequest))));
    }

    private String createPrompt(UserRequest userRequest) {
        StringBuilder prompt = new StringBuilder();
        prompt.append("Generate a question about ").append(userRequest.getTopic()).append(". ");
        
        if (userRequest.getRequirements().toLowerCase().contains("mc")) {
            prompt.append("Make it a multiple-choice question with four options (A, B, C, D) and one correct answer.");
        } else {
            prompt.append("Don't explain why you made the question, don't give a title such as here's a question about blah blah. just ask the question. The question should guide students to write a code block or free response based on these requirements: ")
                  .append(userRequest.getRequirements()).append(". ");
        }
        
        prompt.append("Format the question according to these instructions: ").append(userRequest.getRequirements()).append(".");
        return prompt.toString();
    }

}

// Class to encapsulate the user's input
@Data // Lombok annotation to generate getters, setters, toString, equals, and hashCode methods
class UserRequest {
    private String topic; // Topic for the question
    private String requirements; // Question format and other requirements
}
