package com.aicoach.backend;

import com.aicoach.backend.entity.UserEntity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:context;MODE=MySQL",
    "spring.datasource.driver-class-name=org.h2.Driver",
    "spring.datasource.username=sa", "spring.datasource.password=",
    "spring.jpa.hibernate.ddl-auto=create-drop", "spring.flyway.enabled=false"
})
class BackendApplicationTests {

    @PersistenceContext EntityManager em;

    @Test
    @Transactional
    void adminCannotBeRemovedByOrdinaryJpaWithdrawal() {
        em.createNativeQuery("""
                INSERT INTO users(id,created_at,email,nickname,password_hash,role)
                VALUES(101,CURRENT_TIMESTAMP,'guard@example.invalid','test','disabled','ADMIN')
                """).executeUpdate();
        UserEntity admin = em.find(UserEntity.class, 101L);
        assertThrows(IllegalStateException.class, () -> em.remove(admin));
    }

    @Test
	void contextLoads() {
	}

}
