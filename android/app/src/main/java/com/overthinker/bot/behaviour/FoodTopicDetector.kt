package com.overthinker.bot.behaviour

import java.util.Locale

enum class FoodCategory {
    FRUIT, VEGETABLE, GRAIN, DAIRY, PROTEIN, SEAFOOD, SNACK, DESSERT,
    DRINK, MEAL, RECIPE, INGREDIENT
}

data class FoodTopic(val name: String, val category: FoodCategory)

class FoodTopicDetector(
    vocabulary: Map<FoodCategory, List<String>> = defaultVocabulary
) {
    private data class Entry(val topic: FoodTopic, val aliases: List<Regex>)

    private val entries = vocabulary.flatMap { (category, names) ->
        names.map { name ->
            val aliases = name.split('|')
            Entry(FoodTopic(aliases.first(), category), aliases.map(::phrase))
        }
    }.sortedByDescending { it.topic.name.count { char -> char == ' ' } }

    fun detect(input: String): FoodTopic? {
        val normalized = normalize(input)
        val contextual = culinaryContext.containsMatchIn(normalized)
        return entries.firstOrNull { entry ->
            entry.aliases.any { it.containsMatchIn(normalized) } && when (entry.topic.name) {
                "apple" -> !appleTechnology.containsMatchIn(normalized) || explicitFoodApple.containsMatchIn(normalized)
                in contextRequired -> contextual || entry.aliases.any { it.matches(normalized) }
                "fish" -> !nonFoodFish.containsMatchIn(normalized) || contextual
                "orange" -> !nonFoodOrange.containsMatchIn(normalized) || contextual
                else -> true
            }
        }?.topic ?: if (generalFoodQuestion.containsMatchIn(normalized)) FoodTopic("food", FoodCategory.MEAL) else null
    }

    companion object {
        private val words = Regex("[^\\p{L}\\p{N}]+")
        internal fun normalize(input: String): String =
            input.lowercase(Locale.ROOT).replace(words, " ").trim()

        private fun phrase(text: String) = Regex("(?<![\\p{L}\\p{N}])${Regex.escape(text)}(?![\\p{L}\\p{N}])")

        private val appleTechnology = Regex("\\b(iphone|ipad|macbook|mac|ios|airpods|watch|phone|company|product|stock|shares|keynote|launch(?:ed|ing)?|technology|software|store|music|tv)\\b")
        private val explicitFoodApple = Regex("\\b(eat(?:ing)?|ate|bake|cooking|sliced|peeled|juice|pie|cider|orchard)\\b")
        private val culinaryContext = Regex("\\b(eat(?:ing)?|ate|cook(?:ing)?|bake|recipe|meal|drink|taste|tastes|ingredient|food|serve|dinner|breakfast|lunch|sweet|salty)\\b")
        private val nonFoodFish = Regex("\\b(fish(?:ing)? (?:tank|for|pond|hook)|pet fish|aquarium)\\b")
        private val nonFoodOrange = Regex("\\b(orange (?:shirt|paint|light|car|colour|color|county)|(?:colou?r|paint) (?:it )?orange)\\b")
        private val generalFoodQuestion = Regex("\\b((?:what|where|should|can|to) (?:\\p{L}+ ){0,4}(?:eat|cook|bake)\\b|food (?:ideas|pairings|combinations))")
        private val contextRequired = setOf("date", "roll", "basil", "salt", "pepper", "jam", "toast", "squash", "turkey")
        private val defaultVocabulary = mapOf(
            FoodCategory.FRUIT to listOf("apple|apples", "banana|bananas", "orange|oranges", "mango|mangoes|mangos", "pineapple", "pear|pears", "peach|peaches", "grape|grapes", "strawberry|strawberries", "blueberry|blueberries", "watermelon", "papaya", "date|dates", "guava", "lemon|lemons", "avocado|avocados"),
            FoodCategory.VEGETABLE to listOf("vegetable|vegetables", "potato|potatoes", "carrot|carrots", "tomato|tomatoes", "onion|onions", "spinach", "cabbage", "broccoli", "cucumber|cucumbers", "eggplant", "squash", "cauliflower", "okra"),
            FoodCategory.GRAIN to listOf("rice", "bread", "oats", "wheat", "quinoa", "barley", "millet", "pasta", "noodle|noodles", "toast"),
            FoodCategory.DAIRY to listOf("milk", "cheese", "yogurt|yoghurt", "butter", "paneer"),
            FoodCategory.PROTEIN to listOf("chicken", "beef", "pork", "tofu", "lentil|lentils", "chickpea|chickpeas", "egg|eggs", "turkey"),
            FoodCategory.SEAFOOD to listOf("fish", "salmon", "shrimp", "prawn|prawns", "tuna", "sardine|sardines"),
            FoodCategory.SNACK to listOf("popcorn", "potato chip|potato chips", "cracker|crackers", "pretzel|pretzels", "cashew|cashews", "peanut|peanuts"),
            FoodCategory.DESSERT to listOf("ice cream", "chocolate", "cake|cakes", "cookie|cookies", "brownie|brownies", "pudding", "gulab jamun"),
            FoodCategory.DRINK to listOf("coffee", "tea", "smoothie|smoothies", "lemonade", "fruit juice", "lassi"),
            FoodCategory.MEAL to listOf("pizza|pizzas", "burger|burgers", "biryani", "sandwich|sandwiches", "salad|salads", "soup|soups", "dosa|dosas", "idli", "curry|curries", "taco|tacos", "sushi", "fried rice", "meal|meals", "roll|rolls"),
            FoodCategory.RECIPE to listOf("recipe|recipes", "meal plan|meal plans", "food pairing|food pairings"),
            FoodCategory.INGREDIENT to listOf("ingredient|ingredients", "flour", "olive oil", "sugar", "salt", "pepper", "basil", "cinnamon", "turmeric", "garlic", "jam")
        )
    }
}
