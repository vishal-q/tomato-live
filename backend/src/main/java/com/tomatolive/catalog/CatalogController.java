package com.tomatolive.catalog;

import com.tomatolive.domain.MenuItemRecord;
import com.tomatolive.domain.OfferRecord;
import com.tomatolive.domain.RestaurantRecord;
import com.tomatolive.repository.OfferRepository;
import com.tomatolive.repository.RestaurantRepository;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
public class CatalogController {

    private final RestaurantRepository restaurantRepository;
    private final OfferRepository offerRepository;

    public CatalogController(RestaurantRepository restaurantRepository, OfferRepository offerRepository) {
        this.restaurantRepository = restaurantRepository;
        this.offerRepository = offerRepository;
    }

    @GetMapping("/restaurants")
    public List<RestaurantRecord> listRestaurants(@RequestParam(defaultValue = "false") boolean openOnly) {
        return restaurantRepository.findAll(openOnly);
    }

    @GetMapping("/restaurants/{restaurantId}")
    public RestaurantDetail getRestaurant(@PathVariable String restaurantId) {
        RestaurantRecord restaurant = restaurantRepository.findById(restaurantId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Restaurant not found"));
        List<MenuItemRecord> menu = restaurantRepository.findMenuByRestaurant(restaurantId);
        return new RestaurantDetail(restaurant, menu);
    }

    @GetMapping("/restaurants/search/menu")
    public List<MenuItemRecord> searchMenu(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Boolean vegetarian,
            @RequestParam(required = false) Long maxPriceCents
    ) {
        return restaurantRepository.searchMenuItems(q, vegetarian, maxPriceCents);
    }

    @GetMapping("/offers")
    public List<OfferRecord> listActiveOffers() {
        return offerRepository.findActive(Instant.now());
    }

    @GetMapping("/offers/{code}/preview")
    public OfferPreview previewOffer(
            @PathVariable String code,
            @RequestParam long subtotalCents
    ) {
        if (subtotalCents < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "subtotalCents must be non-negative");
        }
        OfferRecord offer = offerRepository.findByCode(code)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Offer code not found"));
        long discountCents = offer.computeDiscountCents(subtotalCents, Instant.now());
        boolean applicable = discountCents > 0;
        return new OfferPreview(offer.code(), offer.title(), applicable, subtotalCents, discountCents, subtotalCents - discountCents);
    }

    public record RestaurantDetail(RestaurantRecord restaurant, List<MenuItemRecord> menuItems) {}

    public record OfferPreview(
            String code,
            String title,
            boolean applicable,
            long subtotalCents,
            long discountCents,
            long totalCents
    ) {}
}
