package my.project.productservice;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * REST API of the Product Service on a real Postgres: status codes, ProblemDetail errors, pagination limits.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, TestData.class})
class ProductApiIT {

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private TestData testData;

    @Test
    void createsAndReadsProduct() throws Exception {
        long brandId = testData.brand();
        long categoryId = testData.category();
        String name = TestData.unique("phone");

        MvcTestResult created = post("/api/v1/products", """
                {"name": "%s", "description": "A phone for the tests", "price": 199.90,
                 "quantity": 3, "brandId": %d, "categoryId": %d}
                """.formatted(name, brandId, categoryId));

        assertThat(created).hasStatus(HttpStatus.CREATED);
        Number id = JsonPath.read(created.getResponse().getContentAsString(), "$.id");
        MvcTestResult read = mvc.get().uri("/api/v1/products/{id}", id).exchange();
        assertThat(read).hasStatusOk();
        assertThat(read).bodyJson().extractingPath("$.name").isEqualTo(name);
        assertThat(read).bodyJson().extractingPath("$.brand.id").asNumber().isEqualTo((int) brandId);
    }

    @Test
    void rejectsProductWithUnknownBrand() {
        long categoryId = testData.category();

        MvcTestResult result = post("/api/v1/products", """
                {"name": "%s", "description": "A phone for the tests", "price": 1,
                 "quantity": 1, "brandId": 999999, "categoryId": %d}
                """.formatted(TestData.unique("p"), categoryId));

        assertThat(result).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("Brand 999999 not found");
    }

    @Test
    void rejectsDuplicateBrand() {
        String name = TestData.unique("brand");
        assertThat(post("/api/v1/brands", "{\"brandName\": \"%s\"}".formatted(name))).hasStatus(HttpStatus.CREATED);

        assertThat(post("/api/v1/brands", "{\"brandName\": \"%s\"}".formatted(name))).hasStatus(HttpStatus.CONFLICT);
    }

    @Test
    void rejectsDeletingBrandThatIsInUse() {
        long productBrand = testData.brand();
        post("/api/v1/products", """
                {"name": "%s", "description": "A phone for the tests", "price": 1,
                 "quantity": 1, "brandId": %d, "categoryId": %d}
                """.formatted(TestData.unique("p"), productBrand, testData.category()));

        assertThat(mvc.delete().uri("/api/v1/brands/{id}", productBrand)).hasStatus(HttpStatus.CONFLICT);
    }

    @Test
    void validatesRequestBody() {
        MvcTestResult result = post("/api/v1/products", "{\"price\": -1}");

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.errors").asMap()
                .containsKeys("name", "description", "price", "quantity", "brandId", "categoryId");
    }

    @Test
    void rejectsUnknownSortProperty() {
        MvcTestResult result = mvc.get().uri("/api/v1/products?sort=password,asc").exchange();

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.errors.sort").isNotNull();
    }

    @Test
    void capsPageSize() {
        MvcTestResult result = mvc.get().uri("/api/v1/brands?size=1000").exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.page.size").isEqualTo(100);
    }

    @Test
    void reservationAboveStockIsConflict() {
        long productId = testData.product(1);

        MvcTestResult result = post("/api/v1/stocks/reserve", """
                [{"productId": %d, "quantity": 2}]
                """.formatted(productId));

        assertThat(result).hasStatus(HttpStatus.CONFLICT);
        assertThat(mvc.get().uri("/api/v1/stocks/availability/{id}", productId))
                .bodyJson().extractingPath("$.quantity").isEqualTo(1);
    }

    private MvcTestResult post(String uri, String json) {
        return mvc.post().uri(uri).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }
}
