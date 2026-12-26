package com.tomatolive.health;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomatolive.db.SqlDatabaseClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(DatabaseHealthController.class)
class DatabaseHealthControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private SqlDatabaseClient sqlDatabaseClient;

    @Test
    void returnsUpWhenTursoPingSucceeds() throws Exception {
        when(sqlDatabaseClient.ping()).thenReturn(true);
        when(sqlDatabaseClient.dialectName()).thenReturn("libsql");

        mockMvc.perform(get("/api/v1/health/db"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.database").value("libsql"));
    }

    @Test
    void returnsServiceUnavailableWhenTursoPingFails() throws Exception {
        when(sqlDatabaseClient.ping()).thenReturn(false);
        when(sqlDatabaseClient.dialectName()).thenReturn("libsql");

        mockMvc.perform(get("/api/v1/health/db"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value("DOWN"))
                .andExpect(jsonPath("$.database").value("libsql"));
    }
}
