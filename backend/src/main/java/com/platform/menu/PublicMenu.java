package com.platform.menu;

import com.platform.restaurant.Restaurants;
import java.util.List;
import java.util.UUID;

public record PublicMenu(Restaurants.Profile restaurant, UUID branchId, List<MenuData.PublicCategory> categories) {}
