package com.bridgelabz.service;

import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.jackson2.JacksonFactory;
import com.google.api.services.drive.Drive;
import com.google.api.services.sheets.v4.Sheets;
import com.google.api.services.sheets.v4.model.*;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.*;

@Service
public class GoogleSheetsDriveService {

    private static final String APPLICATION_NAME = "Google Classroom CSV Exporter";
    private static final JacksonFactory JSON_FACTORY = JacksonFactory.getDefaultInstance();

    // Sanitize sheet/tab name
    private String sanitizeSheetName(String sheetName) {
        return sheetName.replaceAll("[^a-zA-Z0-9_]", "_");
    }

    // Batch update multiple sheets
    private void batchUpdateSheetData(
            Sheets sheetsService,
            String spreadsheetId,
            Map<String, List<List<Object>>> allSheetsData
    ) throws IOException {
        List<ValueRange> data = new ArrayList<>();
        for (Map.Entry<String, List<List<Object>>> entry : allSheetsData.entrySet()) {
            String sheetName = entry.getKey();
            List<List<Object>> values = entry.getValue();
            ValueRange valueRange = new ValueRange().setRange(sheetName + "!A1").setValues(values);
            data.add(valueRange);
        }
        BatchUpdateValuesRequest body = new BatchUpdateValuesRequest()
                .setValueInputOption("RAW")
                .setData(data);
        sheetsService.spreadsheets().values().batchUpdate(spreadsheetId, body).execute();
    }

    public String exportToGoogleSheetForBatch(
            String batchName,
            Map<String, Map<String, AbstractMap.SimpleEntry<String, String>>> courseStudentData,
            Map<String, List<String>> courseWorkTitles,
            String accessToken,
            String driveFolderId
    ) throws IOException {
        try {
            Sheets sheetsService = getSheetsService(accessToken);
            Drive driveService = getDriveService(accessToken);

            // Create spreadsheet
            Spreadsheet spreadsheet = new Spreadsheet()
                    .setProperties(new SpreadsheetProperties().setTitle(batchName));
            spreadsheet = sheetsService.spreadsheets().create(spreadsheet).execute();
            String spreadsheetId = spreadsheet.getSpreadsheetId();

            // Add course tabs
            List<Request> sheetRequests = new ArrayList<>();
            Map<String, String> sanitizedNameMap = new HashMap<>();
            for (String courseName : courseStudentData.keySet()) {
                String sheetTitle = sanitizeSheetName(courseName);
                if (sheetTitle.length() > 100) sheetTitle = sheetTitle.substring(0, 100);
                sanitizedNameMap.put(courseName, sheetTitle);
                AddSheetRequest addSheetRequest = new AddSheetRequest()
                        .setProperties(new SheetProperties().setTitle(sheetTitle));
                sheetRequests.add(new Request().setAddSheet(addSheetRequest));
            }
            if (!sheetRequests.isEmpty()) {
                BatchUpdateSpreadsheetRequest batchRequest = new BatchUpdateSpreadsheetRequest()
                        .setRequests(sheetRequests);
                sheetsService.spreadsheets().batchUpdate(spreadsheetId, batchRequest).execute();
            }

            // Individual course tab data
            Map<String, List<List<Object>>> allSheetsData = new HashMap<>();
            for (Map.Entry<String, Map<String, AbstractMap.SimpleEntry<String, String>>> courseEntry : courseStudentData.entrySet()) {
                String courseName = courseEntry.getKey();
                Map<String, AbstractMap.SimpleEntry<String, String>> studentRows = courseEntry.getValue();
                List<String> courseworkTitles = courseWorkTitles.getOrDefault(courseName, new ArrayList<>());
                String sheetTitle = sanitizedNameMap.get(courseName);
                List<List<Object>> values = new ArrayList<>();

                // Header row
                List<Object> header = new ArrayList<>();
                header.add("Name");
                header.add("Email");
                header.addAll(courseworkTitles);
                header.add("NumOfSubmission");
                header.add("%Submission");
                values.add(header);

                // Student rows
                for (Map.Entry<String, AbstractMap.SimpleEntry<String, String>> studentEntry : studentRows.entrySet()) {
                    String studentName = studentEntry.getKey();
                    String email = studentEntry.getValue().getKey();
                    String[] statusValues = studentEntry.getValue().getValue().split(",");

                    int submissions = 0;
                    for (String status : statusValues) {
                        if ("Submitted".equalsIgnoreCase(status.trim())
                                || "Turned in".equalsIgnoreCase(status.trim())) {
                            submissions++;
                        }
                    }
                    int totalCourseworks = courseworkTitles.size();
                    double percentage = totalCourseworks > 0 ? (submissions * 100.0 / totalCourseworks) : 0.0;

                    List<Object> row = new ArrayList<>();
                    row.add(studentName);
                    row.add(email);
                    row.addAll(Arrays.asList(statusValues));
                    row.add(submissions);
                    row.add(String.format("%.2f", percentage) + "%");
                    values.add(row);
                }
                allSheetsData.put(sheetTitle, values);
            }

            //  summary tabs for batches
            Map<String, List<List<Object>>> summarySheets = new HashMap<>();
            Map<String, List<Map.Entry<String, Map<String, AbstractMap.SimpleEntry<String, String>>>>> batchGroups = new HashMap<>();

            // Group courses by batch prefix (B1, B2, B3, B4)
            for (Map.Entry<String, Map<String, AbstractMap.SimpleEntry<String, String>>> entry : courseStudentData.entrySet()) {
                String courseName = entry.getKey();
                String batchPrefix = "Other";
                if (courseName.startsWith("B1")) batchPrefix = "B1";
                else if (courseName.startsWith("B2")) batchPrefix = "B2";
                else if (courseName.startsWith("B3")) batchPrefix = "B3";
                else if (courseName.startsWith("B4")) batchPrefix = "B4";

                batchGroups.computeIfAbsent(batchPrefix, k -> new ArrayList<>()).add(entry);
            }


            int studentsCount = 0;
            int totalSubmitted = 0;
            int totalNotSubmitted = 0;

            for (Map.Entry<String, List<Map.Entry<String, Map<String, AbstractMap.SimpleEntry<String, String>>>>> batchEntry : batchGroups.entrySet()) {
                String batchPrefix = batchEntry.getKey();
                List<List<Object>> batchSummary = new ArrayList<>();
                batchSummary.add(Arrays.asList("LabID", "Total Students", "#Submitted", "Not Submitted",
                        "0-25% Submission", "25-50% Submission", "50-75% Submission", "75-100% Submission"));

                // reset counters for each batch
                int batchStudentsCount = 0;
                int batchSubmitted = 0;
                int batchNotSubmitted = 0;
                int batchP0_25 = 0, batchP25_50 = 0, batchP50_75 = 0, batchP75_100 = 0;

                for (Map.Entry<String, Map<String, AbstractMap.SimpleEntry<String, String>>> courseEntry : batchEntry.getValue()) {
                    String courseName = courseEntry.getKey();
                    Map<String, AbstractMap.SimpleEntry<String, String>> students = courseEntry.getValue();

                    int totalStudents = students.size();
                    int submittedCount = 0;
                    int p0_25 = 0, p25_50 = 0, p50_75 = 0, p75_100 = 0;

                    // loop through students
                    for (AbstractMap.SimpleEntry<String, String> studentEntry : students.values()) {
                        String[] statuses = studentEntry.getValue().split(",");
                        int submissions = 0;
                        for (String status : statuses) {
                            if ("Submitted".equalsIgnoreCase(status.trim())
                                    || "Turned in".equalsIgnoreCase(status.trim())) {
                                submissions++;
                            }
                        }

                        if (submissions > 0) submittedCount++;

                        double percentage = statuses.length > 0 ? (submissions * 100.0 / statuses.length) : 0.0;
                        if (percentage <= 25) p0_25++;
                        else if (percentage <= 50) p25_50++;
                        else if (percentage <= 75) p50_75++;
                        else p75_100++;
                    }

                    int notSubmitted = totalStudents - submittedCount;

                    // update batch totals
                    batchStudentsCount += totalStudents;
                    batchSubmitted += submittedCount;
                    batchNotSubmitted += notSubmitted;
                    batchP0_25 += p0_25;
                    batchP25_50 += p25_50;
                    batchP50_75 += p50_75;
                    batchP75_100 += p75_100;

                    // update overall totals
                    studentsCount += totalStudents;
                    totalSubmitted += submittedCount;
                    totalNotSubmitted += notSubmitted;

                    batchSummary.add(Arrays.asList(courseName, totalStudents, submittedCount, notSubmitted,
                            p0_25, p25_50, p50_75, p75_100));
                }

                batchSummary.add(Arrays.asList(
                        "TOTAL",
                        batchStudentsCount,
                        batchSubmitted,
                        batchNotSubmitted,
                        batchP0_25,
                        batchP25_50,
                        batchP50_75,
                        batchP75_100
                ));

                summarySheets.put(batchPrefix + "_Summary", batchSummary);
            }


            // Add summary tabs to spreadsheet
            for (String summaryTabName : summarySheets.keySet()) {
                AddSheetRequest summaryTab = new AddSheetRequest()
                        .setProperties(new SheetProperties().setTitle(summaryTabName));
                BatchUpdateSpreadsheetRequest addTabRequest = new BatchUpdateSpreadsheetRequest()
                        .setRequests(Collections.singletonList(new Request().setAddSheet(summaryTab)));
                sheetsService.spreadsheets().batchUpdate(spreadsheetId, addTabRequest).execute();
                allSheetsData.put(summaryTabName, summarySheets.get(summaryTabName));
            }

            // Write all sheets data
            batchUpdateSheetData(sheetsService, spreadsheetId, allSheetsData);

            // Move spreadsheet to Drive folder
            driveService.files().update(spreadsheetId, null)
                    .setAddParents(driveFolderId)
                    .setFields("id, parents")
                    .execute();

            return "https://docs.google.com/spreadsheets/d/" + spreadsheetId;

        } catch (GeneralSecurityException e) {
            throw new RuntimeException("Failed to export sheet: " + e.getMessage(), e);
        }
    }

    private Sheets getSheetsService(String accessToken) throws GeneralSecurityException, IOException {
        NetHttpTransport httpTransport = GoogleNetHttpTransport.newTrustedTransport();
        return new Sheets.Builder(httpTransport, JSON_FACTORY, request -> {
            request.getHeaders().setAuthorization("Bearer " + accessToken);
        }).setApplicationName(APPLICATION_NAME).build();
    }

    private Drive getDriveService(String accessToken) throws GeneralSecurityException, IOException {
        NetHttpTransport httpTransport = GoogleNetHttpTransport.newTrustedTransport();
        return new Drive.Builder(httpTransport, JSON_FACTORY, request -> {
            request.getHeaders().setAuthorization("Bearer " + accessToken);
        }).setApplicationName(APPLICATION_NAME).build();
    }
}
