package vn.medipass;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.MOCK,
    properties = {
        "spring.datasource.url=jdbc:h2:mem:account-lifecycle-test;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.mail.host=localhost",
        "medipass.crypto-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "medipass.audit-key=integration-test-only-audit-key-change-me",
        "medipass.bootstrap-admin-email=admin-integration@example.test",
        "medipass.bootstrap-admin-password=StrongAdminPassword123"
    }
)
@AutoConfigureMockMvc
class AccountLifecycleIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockBean JavaMailSender mailSender;

    @Test
    void doctorMustVerifyEmailAndBeApprovedBeforeLogin() throws Exception {
        reset(mailSender);
        Csrf csrf = csrf();
        byte[] proofBytes = new byte[]{(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
        MockMultipartFile proof = new MockMultipartFile(
            "licenseDocument", "license.png", "image/png",
            proofBytes
        );
        MockHttpServletRequestBuilder registration = multipart("/api/auth/register")
            .file(proof)
            .param("email", "doctor-flow@example.test")
            .param("password", "StrongDoctorPassword123")
            .param("fullName", "Integration Doctor")
            .param("accountType", "DOCTOR")
            .param("facilityName", "Integration Clinic")
            .param("licenseNumber", "MED-123")
            .param("privacyConsent", "true")
            .cookie(csrf.cookie())
            .header("X-XSRF-TOKEN", csrf.token());
        mvc.perform(registration).andExpect(status().isAccepted());

        String code = otpFromEmail();
        MvcResult verification = mvc.perform(post("/api/auth/register/verify")
                .cookie(csrf.cookie())
                .header("X-XSRF-TOKEN", csrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(new AccountLifecycleController.OtpInput("doctor-flow@example.test", code))))
            .andExpect(status().isOk())
            .andReturn();
        assertTrue(json.readTree(verification.getResponse().getContentAsByteArray())
            .get("message").asText().contains("administrator review"));

        mvc.perform(login("doctor-flow@example.test", "StrongDoctorPassword123", csrf))
            .andExpect(status().isUnauthorized());

        MvcResult adminLogin = mvc.perform(login("admin-integration@example.test", "StrongAdminPassword123", csrf))
            .andExpect(status().isOk())
            .andReturn();
        MvcResult accountList = mvc.perform(get("/api/admin/accounts")
                .session((org.springframework.mock.web.MockHttpSession) adminLogin.getRequest().getSession(false)))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode doctor = findAccount(
            json.readTree(accountList.getResponse().getContentAsByteArray()), "doctor-flow@example.test"
        );
        assertNotNull(doctor);
        long id = doctor.get("id").asLong();

        mvc.perform(get("/api/admin/accounts/{id}/license-document", id)
                .session((org.springframework.mock.web.MockHttpSession) adminLogin.getRequest().getSession(false)))
            .andExpect(status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                .contentType(MediaType.IMAGE_PNG))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().bytes(proofBytes));

        mvc.perform(post("/api/admin/accounts/{id}/doctor/approve", id)
                .session((org.springframework.mock.web.MockHttpSession) adminLogin.getRequest().getSession(false))
                .cookie(csrf.cookie())
                .header("X-XSRF-TOKEN", csrf.token()))
            .andExpect(status().isOk());

        MvcResult doctorLogin = mvc.perform(login("doctor-flow@example.test", "StrongDoctorPassword123", csrf))
            .andExpect(status().isOk())
            .andReturn();
        mvc.perform(get("/api/auth/me")
                .session((org.springframework.mock.web.MockHttpSession) doctorLogin.getRequest().getSession(false)))
            .andExpect(status().isOk());

        mvc.perform(post("/api/admin/accounts/{id}/suspend", id)
                .session((org.springframework.mock.web.MockHttpSession) adminLogin.getRequest().getSession(false))
                .cookie(csrf.cookie())
                .header("X-XSRF-TOKEN", csrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(new AccountLifecycleController.ReviewInput("Verification required"))))
            .andExpect(status().isOk());
        mvc.perform(get("/api/auth/me")
                .session((org.springframework.mock.web.MockHttpSession) doctorLogin.getRequest().getSession(false)))
            .andExpect(status().isUnauthorized());
    }

    private Csrf csrf() throws Exception {
        MvcResult result = mvc.perform(get("/api/auth/csrf")).andExpect(status().isOk()).andReturn();
        JsonNode body = json.readTree(result.getResponse().getContentAsByteArray());
        Cookie cookie = result.getResponse().getCookie("XSRF-TOKEN");
        assertNotNull(cookie);
        return new Csrf(body.get("token").asText(), cookie);
    }

    private MockHttpServletRequestBuilder login(String email, String password, Csrf csrf) {
        return post("/api/auth/login")
            .param("username", email)
            .param("password", password)
            .cookie(csrf.cookie())
            .header("X-XSRF-TOKEN", csrf.token());
    }

    private String otpFromEmail() {
        org.mockito.ArgumentCaptor<SimpleMailMessage> captor =
            org.mockito.ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(captor.capture());
        String body = captor.getValue().getText();
        Matcher matcher = Pattern.compile("\\b(\\d{6})\\b").matcher(body);
        assertTrue(matcher.find());
        return matcher.group(1);
    }

    private JsonNode findAccount(JsonNode accounts, String email) {
        for (JsonNode account : accounts) {
            if (email.equals(account.path("email").asText())) return account;
        }
        return null;
    }

    private record Csrf(String token, Cookie cookie) {}
}
