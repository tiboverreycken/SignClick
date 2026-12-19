package com.klanting.signclick.logicLayer.companyLogic.producible;

import com.klanting.signclick.logicLayer.companyLogic.CompanyI;
import com.tverreycken.statefulsql.ClassFlush;

@ClassFlush
public class License extends Producible {

    public CompanyI getFrom() {
        return from;
    }

    public CompanyI getTo() {
        return to;
    }

    public Product getProduct() {
        return product;
    }

    public Double getWeeklyCost() {
        return weeklyCost;
    }

    private CompanyI from;
    private CompanyI to;
    private Product product;

    private Double weeklyCost;

    public Double getCostIncrease() {
        return costIncrease;
    }

    public Double getRoyaltyFee() {
        return royaltyFee;
    }

    private Double costIncrease;
    private Double royaltyFee;

    public double frozenByLicenseCost = 0;
    public boolean isFrozenByLicenseCost() {
        return frozenByLicenseCost > 0;
    }

    public License(CompanyI from, CompanyI to, Product product, Double weeklyCost,
                   Double costIncrease, Double royaltyFee){
        this.from = from.getRef();
        this.to = to.getRef();
        this.product = product;
        this.weeklyCost = weeklyCost;
        this.costIncrease = costIncrease;
        this.royaltyFee = royaltyFee;
    }

    @Override
    public boolean equals(Object obj) {
        if (obj instanceof License license){
            return (license.product.getMaterial().equals(getProduct().getMaterial()))
                    && (license.getFrom().equals(getFrom()))
                    && (license.getTo().equals(getTo()));
        }
        return false;
    }

    public double getPrice() {
        return this.product.getPrice()*(1.0+getRoyaltyFee()+getCostIncrease());
    }
}
