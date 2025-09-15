package com.bridgelabz.controller;

import com.bridgelabz.service.GoogleClassroomService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ClassroomController {

    @Autowired
    private GoogleClassroomService classroomService;

    @Autowired
    private OAuth2AuthorizedClientService clientService;

    @GetMapping("/classroom/all-student-submissions")
    public ResponseEntity<?> getAllCourseWiseCSVs(OAuth2AuthenticationToken authToken) {
        OAuth2AuthorizedClient client = clientService.loadAuthorizedClient(
                authToken.getAuthorizedClientRegistrationId(),
                authToken.getName());

        if (client == null || client.getAccessToken() == null) {
            return ResponseEntity.status(401).body("No valid access token found.");
        }

        try {
            classroomService.exportAllCoursesData(client.getAccessToken().getTokenValue());
            return ResponseEntity.ok("All Sheets exported successfully!");
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseEntity.status(500).body("Error: " + e.getMessage());
        }
    }
}
