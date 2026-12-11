package vn.medipass;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.*;
import java.io.ByteArrayOutputStream;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.client.j2se.MatrixToImageWriter;

@RestController
@RequestMapping("/api")
public class ApiController {
    private final HealthRecordRepository records; private final ShareSessionRepository shares; private final DoctorContributionRepository contributions; private final CryptoService crypto; private final AuditService audit; private final ObjectMapper json; private final AccountRepository accounts; private final SecurityAlertService securityAlerts;
    private final FcmPushService push;
    private final DeviceIdentityService deviceIdentity;
    public ApiController(HealthRecordRepository records,ShareSessionRepository shares,DoctorContributionRepository contributions,CryptoService crypto,AuditService audit,ObjectMapper json,AccountRepository accounts,SecurityAlertService securityAlerts,FcmPushService push,DeviceIdentityService deviceIdentity){this.records=records;this.shares=shares;this.contributions=contributions;this.crypto=crypto;this.audit=audit;this.json=json;this.accounts=accounts;this.securityAlerts=securityAlerts;this.push=push;this.deviceIdentity=deviceIdentity;}

    @GetMapping("/health") public Map<String,String> health(){return Map.of("status","ok","service","MediPass API");}
    @GetMapping("/auth/csrf") public Map<String,String> csrf(CsrfToken token){return Map.of("token",token.getToken());}
    @GetMapping("/auth/me") public Map<String,Object> me(Authentication a){Account account=accounts.findByEmailIgnoreCase(a.getName()).orElseThrow();Map<String,Object> result=new LinkedHashMap<>();result.put("email",account.email);result.put("fullName",account.fullName);result.put("facilityName",Objects.toString(account.facilityName,""));result.put("roles",a.getAuthorities().stream().map(Object::toString).toList());result.put("consentWithdrawn",account.consentWithdrawnAt!=null);result.put("consentVersion",account.consentPolicyVersion);result.put("consentPolicyHash",account.consentPolicyHash);result.put("consentScopes",account.consentScopes==null?List.of():List.of(account.consentScopes.split(",")));return result;}

    @GetMapping("/records") @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    public List<Map<String,Object>> myRecords(Authentication a){List<HealthRecord> rows=records.findByOwnerOrderByCreatedAtDesc(a.getName());audit.append(a.getName(),"RECORDS_LIST",rows.size()+" records");List<Map<String,Object>> result=new ArrayList<>(rows.stream().map(this::recordView).toList());result.addAll(contributions.findByOwnerOrderByCreatedAtDesc(a.getName()).stream().filter(c->"APPROVED".equals(c.status)).map(this::contributionRecordView).toList());return result;}
    @PostMapping("/records") @PreAuthorize("hasRole('PATIENT')") @Transactional
    public Map<String,Object> addRecord(Authentication a,@Valid @RequestBody RecordInput input){String id=UUID.randomUUID().toString();Instant now=Instant.now();HealthRecord r=new HealthRecord(id,a.getName(),encrypt(Map.of("title",input.title(),"type",input.type(),"date",Objects.toString(input.date(),now.toString()),"place",Objects.toString(input.place(),"Hồ sơ cá nhân"),"diagnosis",Objects.toString(input.diagnosis(),""))),now);records.save(r);audit.append(a.getName(),"RECORD_CREATE",id);return recordView(r);}
    @DeleteMapping("/records/{id}") @PreAuthorize("hasRole('PATIENT')") @Transactional
    public Map<String,String> deleteRecord(Authentication a,@PathVariable String id){HealthRecord r=records.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND));if(!r.owner.equals(a.getName()))throw new ResponseStatusException(HttpStatus.NOT_FOUND);records.delete(r);audit.append(a.getName(),"RECORD_DELETE",id);return Map.of("status","deleted");}

    @PostMapping("/shares") @PreAuthorize("hasRole('PATIENT')") @Transactional
    public Map<String,Object> createShare(Authentication a,@Valid @RequestBody ShareInput input){Instant now=Instant.now();String token=crypto.randomToken();ShareSession s=new ShareSession();s.id=UUID.randomUUID().toString();s.owner=a.getName();s.tokenHash=crypto.sha256(token);s.encryptedScope=encrypt(input.scopes());s.allowDoctorNotes=Boolean.TRUE.equals(input.allowDoctorNotes());s.createdAt=now;s.expiresAt=now.plusSeconds(input.durationMinutes()*60L);s.qrExpiresAt=now.plusSeconds(300);s.consumed=false;s.requested=false;s.approved=false;s.revoked=false;shares.save(s);audit.append(a.getName(),"SHARE_CREATE",s.id);return Map.of("id",s.id,"token",token,"qrDataUrl",qrDataUrl(token),"scopes",input.scopes(),"allowDoctorNotes",Boolean.TRUE.equals(s.allowDoctorNotes),"expiresAt",s.expiresAt,"qrExpiresAt",s.qrExpiresAt,"status","awaiting_scan");}
    @PostMapping("/shares/scan") @PreAuthorize("hasRole('DOCTOR')") @Transactional
    public Map<String,Object> scan(Authentication a,@Valid @RequestBody ScanInput input){ShareSession s=shares.lockByTokenHash(crypto.sha256(input.token())).orElse(null);if(s==null){securityAlerts.record("QR_INVALID","MEDIUM",a.getName(),"Mã QR không hợp lệ.");throw new ResponseStatusException(HttpStatus.NOT_FOUND,"QR không hợp lệ");}Instant now=Instant.now();if(s.consumed||s.revoked||s.qrExpiresAt.isBefore(now)||s.expiresAt.isBefore(now)){securityAlerts.record("QR_REPLAY","HIGH",a.getName(),"Quét lại mã QR đã hết hạn, bị thu hồi hoặc đã dùng.");throw new ResponseStatusException(HttpStatus.GONE,"QR đã hết hạn hoặc đã dùng");}s.consumed=true;s.requested=true;s.doctor=a.getName();Account doctor=accounts.findByEmailIgnoreCase(a.getName()).orElseThrow();audit.append(a.getName(),s.owner,"SHARE_SCAN_REQUEST",s.id);push.notifyOwner(s.owner,"SHARE_REQUEST");return Map.of("id",s.id,"patient",s.owner,"doctorName",doctor.fullName,"doctorFacility",Objects.toString(doctor.facilityName,""),"status","awaiting_patient_approval");}
    @PostMapping("/shares/{id}/approve") @PreAuthorize("hasRole('PATIENT')") @Transactional
    public Map<String,Object> approve(Authentication a,@PathVariable String id){ShareSession s=ownedShare(a.getName(),id);if(!s.requested||s.revoked||s.expiresAt.isBefore(Instant.now()))throw new ResponseStatusException(HttpStatus.CONFLICT,"Phiên không chờ xác nhận");s.approved=true;audit.append(a.getName(),"SHARE_APPROVE",id);return shareView(s,a.getName());}
    @PostMapping("/shares/{id}/deny") @PreAuthorize("hasRole('PATIENT')") @Transactional
    public Map<String,String> deny(Authentication a,@PathVariable String id){ShareSession s=ownedShare(a.getName(),id);s.revoked=true;audit.append(a.getName(),"SHARE_DENY",id);return Map.of("status","denied");}
    @PostMapping("/shares/{id}/revoke") @PreAuthorize("hasRole('PATIENT')") @Transactional
    public Map<String,String> revoke(Authentication a,@PathVariable String id){ShareSession s=ownedShare(a.getName(),id);s.revoked=true;audit.append(a.getName(),"SHARE_REVOKE",id);return Map.of("status","revoked");}
    @GetMapping("/shares") @PreAuthorize("hasRole('PATIENT')") @Transactional(readOnly=true)
    public List<Map<String,Object>> patientShares(Authentication a){return shares.findByOwnerOrderByCreatedAtDesc(a.getName()).stream().map(s->shareView(s,a.getName())).toList();}
    @GetMapping("/shares/doctor") @PreAuthorize("hasRole('DOCTOR')") @Transactional(readOnly=true)
    public List<Map<String,Object>> doctorShares(Authentication a){return shares.findByDoctorOrderByCreatedAtDesc(a.getName()).stream().filter(s->s.approved&&!s.revoked&&!s.expiresAt.isBefore(Instant.now())).map(s->shareView(s,s.owner)).toList();}
    @GetMapping("/shares/{id}/records") @PreAuthorize("hasRole('DOCTOR')") @Transactional
    public List<Map<String,Object>> readShared(Authentication a,@PathVariable String id,HttpServletRequest request){ShareSession s=shares.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND));if(!Objects.equals(s.doctor,a.getName())||!s.approved||s.revoked||s.expiresAt.isBefore(Instant.now()))throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Phiên chia sẻ không còn hiệu lực");List<String> scope=decryptList(s.encryptedScope);audit.append(a.getName(),s.owner,"SHARED_RECORDS_READ",id,deviceIdentity.labelForAudit(a.getName(),request));List<Map<String,Object>> result=new ArrayList<>(records.findByOwnerOrderByCreatedAtDesc(s.owner).stream().map(this::recordView).toList());result.addAll(contributions.findByOwnerOrderByCreatedAtDesc(s.owner).stream().filter(c->"APPROVED".equals(c.status)).map(this::contributionRecordView).toList());return result.stream().filter(r->scope.contains("Tất cả hồ sơ")||scope.contains(Objects.toString(r.get("type"),""))||scope.contains(Objects.toString(r.get("title"),""))).toList();}

    @GetMapping("/activity") @PreAuthorize("hasRole('PATIENT')") @Transactional(readOnly=true)
    public List<Map<String,Object>> patientActivity(Authentication a){return audit.listForOwner(a.getName());}

    @GetMapping("/admin/audit") @PreAuthorize("hasRole('ADMIN')") public Map<String,Object> verifyAudit(){return audit.verify();}
    @GetMapping("/admin/audit/events") @PreAuthorize("hasRole('ADMIN')") public List<Map<String,Object>> auditEvents(){return audit.list();}

    private ShareSession ownedShare(String owner,String id){ShareSession s=shares.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND));if(!s.owner.equals(owner))throw new ResponseStatusException(HttpStatus.NOT_FOUND);return s;}
    private Map<String,Object> shareView(ShareSession s,String owner){List<String> scopes=decryptList(s.encryptedScope);Account doctor=s.doctor==null?null:accounts.findByEmailIgnoreCase(s.doctor).orElse(null);Map<String,Object> result=new LinkedHashMap<>();result.put("id",s.id);result.put("owner",owner);result.put("doctor",Objects.toString(s.doctor,""));result.put("doctorName",doctor==null?"":doctor.fullName);result.put("doctorFacility",doctor==null?"":Objects.toString(doctor.facilityName,""));result.put("scopes",scopes);result.put("allowDoctorNotes",Boolean.TRUE.equals(s.allowDoctorNotes));result.put("expiresAt",s.expiresAt);result.put("requested",s.requested);result.put("approved",s.approved);result.put("revoked",s.revoked);result.put("qrExpired",s.qrExpiresAt.isBefore(Instant.now()));return result;}
    private Map<String,Object> recordView(HealthRecord r){try{Map<String,Object> m=json.readValue(crypto.decrypt(r.encryptedPayload),new TypeReference<>(){});m.put("id",r.id);m.put("createdAt",r.createdAt);return m;}catch(Exception e){throw new IllegalStateException(e);}}
    private Map<String,Object> contributionRecordView(DoctorContribution contribution){try{Map<String,Object> payload=json.readValue(crypto.decrypt(contribution.encryptedPayload),new TypeReference<>(){});Map<String,Object> result=new LinkedHashMap<>();result.put("id",contribution.id);result.put("title",payload.get("title"));result.put("type","PRESCRIPTION".equals(payload.get("type"))?"Đơn thuốc":"Ghi chú");result.put("date",contribution.createdAt.toString());result.put("place","Bác sĩ "+contribution.doctor);result.put("content",payload.get("content"));result.put("createdAt",contribution.createdAt);return result;}catch(Exception e){throw new IllegalStateException(e);}}
    private String encrypt(Object value){try{return crypto.encrypt(json.writeValueAsString(value));}catch(Exception e){throw new IllegalArgumentException(e);}}
    private String qrDataUrl(String token){try{var hints=Map.<EncodeHintType,Object>of(EncodeHintType.MARGIN,2);var matrix=new QRCodeWriter().encode(token,BarcodeFormat.QR_CODE,360,360,hints);BufferedImage image=MatrixToImageWriter.toBufferedImage(matrix);ByteArrayOutputStream out=new ByteArrayOutputStream();ImageIO.write(image,"PNG",out);return "data:image/png;base64,"+Base64.getEncoder().encodeToString(out.toByteArray());}catch(Exception e){throw new IllegalStateException("Could not render share QR",e);}}
    private List<String> decryptList(String value){try{return json.readValue(crypto.decrypt(value),new TypeReference<>(){});}catch(Exception e){throw new IllegalStateException(e);}}
    public record RecordInput(@NotBlank @jakarta.validation.constraints.Size(max=160) String title,
                             @NotBlank @jakarta.validation.constraints.Size(max=40) String type,
                             @jakarta.validation.constraints.Size(max=40) String date,
                             @jakarta.validation.constraints.Size(max=160) String place,
                             @jakarta.validation.constraints.Size(max=2000) String diagnosis){}
    public record ShareInput(@NotEmpty List<@NotBlank String> scopes,int durationMinutes,Boolean allowDoctorNotes){public ShareInput{if(!List.of(15,30,120,1440).contains(durationMinutes))throw new IllegalArgumentException("Thời hạn không hợp lệ");}}
    public record ScanInput(@NotBlank String token){}
    @ExceptionHandler(IllegalArgumentException.class) @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String,String> invalid(IllegalArgumentException e){return Map.of("error",Objects.toString(e.getMessage(),"Dữ liệu không hợp lệ"));}
}
