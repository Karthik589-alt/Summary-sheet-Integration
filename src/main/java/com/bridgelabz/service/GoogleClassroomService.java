package com.bridgelabz.service;

import com.bridgelabz.csvUtiles.CSVWriterUtil;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.AbstractMap.SimpleEntry;

@Service
public class GoogleClassroomService {

    @Autowired
    private CourseService courseService;

    @Autowired
    private StudentService studentService;

    @Autowired
    private CourseworkService courseworkService;

    @Autowired
    private SubmissionService submissionService;

    @Autowired
    private GoogleSheetsDriveService sheetExporterService;

    private static final String DRIVE_FOLDER_ID = "1TBOjVXLuCXaVuG_EU0jZrPUnAT2yd9QW";

    /**
     * Export all course data to Google Sheets, organized by batches.
     *
     * @param accessToken the OAuth2 access token for Google APIs
     * @return list of URLs of the created Google Sheets for each batch
     * @throws Exception if an error occurs during the export process
     */
    public List<String> exportAllCoursesData(String accessToken) throws Exception {
        List<String> savedSheetsUrls = new ArrayList<>();

        // Structure to hold student data organized by batch -> course -> student -> (email, CSV row string)
        Map<String, Map<String, Map<String, SimpleEntry<String, String>>>> batchStudentDataMap = new TreeMap<>();
        Map<String, Map<String, List<String>>> batchCourseworkMap = new TreeMap<>();

        // Fetch all courses
        List<JsonNode> courses = courseService.getAllCourses(accessToken);

        for (JsonNode course : courses) {
            String courseId = course.path("id").asText();
            String courseName = course.path("name").asText().replaceAll("[^a-zA-Z0-9]", "_");
            String batchKey = getBatchKeyFromCourseName(courseName);

            // Fetch student data for the course
            Map<String, Map<String, String>> studentsData = studentService.getStudents(courseId, accessToken);

            // Fetch coursework titles
            Map<String, String> courseworkMap = courseworkService.getCourseworkTitles(courseId, accessToken);
            List<String> courseworkTitles = new ArrayList<>(courseworkMap.values());

            // Get submissions for the coursework and students
            submissionService.getSubmissions(courseId, accessToken, courseworkMap, studentsData);

            // Fill in missing coursework as "Missing"
            for (Map<String, String> student : studentsData.values()) {
                for (String title : courseworkTitles) {
                    student.putIfAbsent(title, "Missing");
                }
            }

            // Optional local CSV backup
            CSVWriterUtil.writeCSV(courseName, studentsData, courseworkTitles);

            // Convert student data to expected format: studentName → (email, CSV row string)
            Map<String, SimpleEntry<String, String>> convertedStudentData = new LinkedHashMap<>();
            for (Map.Entry<String, Map<String, String>> entry : studentsData.entrySet()) {
                Map<String, String> studentMap = entry.getValue();
                String studentName = studentMap.getOrDefault("name", entry.getKey());
                String email = studentMap.getOrDefault("email", "");

                StringBuilder rowBuilder = new StringBuilder();
                for (String title : courseworkTitles) {
                    rowBuilder.append(",").append(studentMap.getOrDefault(title, "Missing"));
                }

                // Remove the leading comma and store the entry
                convertedStudentData.put(studentName, new SimpleEntry<>(email, rowBuilder.substring(1)));
            }

            // Organize the data by batch and course
            batchStudentDataMap
                    .computeIfAbsent(batchKey, k -> new LinkedHashMap<>())
                    .put(courseName, convertedStudentData);

            batchCourseworkMap
                    .computeIfAbsent(batchKey, k -> new LinkedHashMap<>())
                    .put(courseName, courseworkTitles);
        }

        // Generate one Google Sheet per batch
        for (String batch : batchStudentDataMap.keySet()) {
            String url = sheetExporterService.exportToGoogleSheetForBatch(
                    batch,
                    batchStudentDataMap.get(batch),
                    batchCourseworkMap.get(batch),
                    accessToken,
                    DRIVE_FOLDER_ID
            );

            savedSheetsUrls.add(url);
            System.out.println(" Sheet created for batch " + batch + ": " + url);
        }

        return savedSheetsUrls;
    }

    /**
     * Extracts the batch key from the course name.
     * If course doesn't match B1-B4, it falls under "Other_Batches".
     *
     * @param courseName the name of the course
     * @return the batch key (B1, B2, B3, B4, or Other_Batches)
     */
    private String getBatchKeyFromCourseName(String courseName) {
        if (courseName.matches(".*B1P\\d+.*")) return "B1";
        if (courseName.matches(".*B2P\\d+.*")) return "B2";
        if (courseName.matches(".*B3P\\d+.*")) return "B3";
        if (courseName.matches(".*B4P\\d+.*")) return "B4";
        return "Other_Batches";
    }
}
