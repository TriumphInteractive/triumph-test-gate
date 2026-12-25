package com.triumphinteractive.testgate.spring.boot.fixtures.recorded;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;

import javax.sql.DataSource;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpOutputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.converter.AbstractHttpMessageConverter;
import org.springframework.http.converter.HttpMessageConverters;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import org.springframework.stereotype.Controller;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Stands for the code that a library asks each time and keeps nothing of. Every test class that uses it enters it. */
final class Each {

    private Each() {
    }

    static String mapped() {
        return " mapped";
    }

    static String extracted() {
        return " extracted";
    }

    static String inTransaction() {
        return "in a transaction";
    }

    static boolean supported() {
        return true;
    }

    static String read() {
        return " read";
    }

    static int deserialized() {
        return 1;
    }
}

class OwnRows implements RowMapper<String> {

    @Override
    public String mapRow(ResultSet rows, int number) throws SQLException {
        return rows.getString(1) + Each.mapped();
    }
}

class OwnExtractor implements ResultSetExtractor<String> {

    @Override
    public String extractData(ResultSet rows) throws SQLException {
        rows.next();
        return rows.getString(1) + Each.extracted();
    }
}

class OwnWork implements TransactionCallback<String> {

    @Override
    public String doInTransaction(TransactionStatus status) {
        return Each.inTransaction();
    }
}

@Configuration(proxyBeanMethods = false)
class JdbcConfiguration {

    @Bean
    DataSource dataSource() {
        return new SimpleDriverDataSource(new org.h2.Driver(), "jdbc:h2:mem:each;DB_CLOSE_DELAY=-1");
    }

    @Bean
    JdbcTemplate jdbc(DataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }

    @Bean
    TransactionTemplate transactions(DataSource dataSource) {
        return new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }
}

@SpringJUnitConfig(JdbcConfiguration.class)
class JdbcFirstRecorded {

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TransactionTemplate transactions;

    @Test
    void test() {
        assertEquals("a mapped", jdbc.query("select 'a'", new OwnRows()).get(0));
        assertEquals("b extracted", jdbc.query("select 'b'", new OwnExtractor()));
        assertEquals("in a transaction", transactions.execute(new OwnWork()));
    }
}

@SpringJUnitConfig(JdbcConfiguration.class)
class JdbcSecondRecorded {

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TransactionTemplate transactions;

    @Test
    void test() {
        assertEquals("c mapped", jdbc.query("select 'c'", new OwnRows()).get(0));
        assertEquals("d extracted", jdbc.query("select 'd'", new OwnExtractor()));
        assertEquals("in a transaction", transactions.execute(new OwnWork()));
    }
}

record Note(String text) {
}

/** Spring MVC asks every converter for every request whether it reads or writes the type. */
class OwnNotes extends AbstractHttpMessageConverter<Note> {

    OwnNotes() {
        super(MediaType.TEXT_PLAIN);
    }

    @Override
    protected boolean supports(Class<?> type) {
        return type == Note.class && Each.supported();
    }

    @Override
    protected Note readInternal(Class<? extends Note> type, HttpInputMessage message) throws IOException {
        return new Note(new String(message.getBody().readAllBytes(), StandardCharsets.UTF_8) + Each.read());
    }

    @Override
    protected void writeInternal(Note note, HttpOutputMessage message) throws IOException {
        message.getBody().write(note.text().getBytes(StandardCharsets.UTF_8));
    }
}

@Controller
class Notes {

    @PostMapping("/note")
    @ResponseBody
    Note note(@RequestBody Note note) {
        return new Note(note.text() + " and written");
    }
}

@Configuration
@EnableWebMvc
class NotesConfiguration implements WebMvcConfigurer {

    @Override
    public void configureMessageConverters(HttpMessageConverters.ServerBuilder builder) {
        builder.addCustomConverter(new OwnNotes());
    }

    @Bean
    Notes notes() {
        return new Notes();
    }

    static String post(WebApplicationContext context, String text) throws Exception {
        return MockMvcBuilders.webAppContextSetup(context).build()
                .perform(MockMvcRequestBuilders.post("/note").contentType(MediaType.TEXT_PLAIN)
                        .accept(MediaType.TEXT_PLAIN).content(text))
                .andReturn().getResponse().getContentAsString();
    }
}

@SpringJUnitWebConfig(NotesConfiguration.class)
class NotesFirstRecorded {

    @Autowired
    WebApplicationContext context;

    @Test
    void test() throws Exception {
        assertEquals("first read and written", NotesConfiguration.post(context, "first"));
    }
}

@SpringJUnitWebConfig(NotesConfiguration.class)
class NotesSecondRecorded {

    @Autowired
    WebApplicationContext context;

    @Test
    void test() throws Exception {
        assertEquals("second read and written", NotesConfiguration.post(context, "second"));
    }
}

@JsonDeserialize(using = OldDeserializer.class)
record Old(int value) {
}

/** Jackson 2 makes one deserializer for a type and keeps it. Reading runs each time. */
class OldDeserializer extends JsonDeserializer<Old> {

    @Override
    public Old deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        return new Old(parser.getIntValue() + Each.deserialized());
    }
}

/** No context: what this mapper keeps, it keeps for every test class of the JVM. */
final class OldJson {

    static final ObjectMapper MAPPER = new ObjectMapper();

    private OldJson() {
    }
}

class OldFirstRecorded {

    @Test
    void test() throws Exception {
        assertEquals(new Old(6), OldJson.MAPPER.readValue("5", Old.class));
    }
}

class OldSecondRecorded {

    @Test
    void test() throws Exception {
        assertEquals(new Old(8), OldJson.MAPPER.readValue("7", Old.class));
    }
}
