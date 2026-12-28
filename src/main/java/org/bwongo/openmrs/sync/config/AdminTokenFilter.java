package org.bwongo.openmrs.sync.config;
import jakarta.servlet.*;import jakarta.servlet.http.*;import org.springframework.http.HttpHeaders;import org.springframework.stereotype.Component;import org.springframework.web.filter.OncePerRequestFilter;import java.io.IOException;
@Component public class AdminTokenFilter extends OncePerRequestFilter {
 private final SyncProperties props; public AdminTokenFilter(SyncProperties p){props=p;}
 @Override protected boolean shouldNotFilter(HttpServletRequest r){return r.getRequestURI().startsWith("/actuator/health");}
 @Override protected void doFilterInternal(HttpServletRequest q,HttpServletResponse s,FilterChain c)throws ServletException,IOException{
 String t=props.getAdminToken();if(t==null||t.isBlank()||"local-development-only".equals(t)||!("Bearer "+t).equals(q.getHeader(HttpHeaders.AUTHORIZATION))){s.sendError(401);return;}c.doFilter(q,s);}
}
