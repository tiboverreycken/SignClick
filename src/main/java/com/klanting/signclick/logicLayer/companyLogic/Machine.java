package com.klanting.signclick.logicLayer.companyLogic;

import com.klanting.signclick.logicLayer.companyLogic.producible.License;
import com.klanting.signclick.logicLayer.companyLogic.logs.itemLogEntry;
import com.klanting.signclick.logicLayer.companyLogic.producible.Product;
import com.klanting.signclick.utils.BlockPosKey;
import com.tverreycken.statefulsql.ClassFlush;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Hopper;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;

import static com.klanting.signclick.utils.Utils.AssertMet;

@ClassFlush
public class Machine {

    private boolean frozenByFunds = false;

    /*
    * productionCount == -1 -> inf production
    * */
    private int productionCount = 0;

    public ItemStack[] results = new ItemStack[3];

    private Product product;

    private License license;

    private final String compName;

    public boolean frozenByMachineFull = false;

    public boolean hopperAllowed = false;

    private BlockPosKey blockPosKey;

    public boolean isFrozenByFunds() {
        return frozenByFunds;
    }

    public void changeProductionCount(int amount){
        /*
        * change the amount that will be produced by the provided value
        * */
        if (productionLooped()){
            return;
        }
        productionCount = Math.max(productionCount+amount, 0);
    }

    public boolean productionLooped(){
        /*
        * verify if the production is looping
        * */
        return productionCount == -1;
    }

    public int getProductionCount(){
        /*
        * retrieve how many items that will be produced
        * */
        if (productionCount == -1){
            return Integer.MAX_VALUE;
        }

        return productionCount;
    }

    public boolean isActive(){
        /*
        * Check if the machine is currently active
        * */

        /*
        * if no product is present -> not active
        * */
        if(product == null){
            return false;
        }

        /*
        * if production is looped -> it is active
        * */
        if(productionLooped()){
            return true;
        }

        return productionCount > 0;
    }

    public void changeProductionLoop(){
        /*
        * When looped production is enabled -> set count to 0, disabling the loop
        * when disabled -> -1, enabling the loop
        * */
        productionCount = productionCount == -1 ? 0: -1;
    }

    public Product getProduct() {
        return product;
    }

    public License getLicense() {
        return license;
    }

    public int getProductionProgress() {
        return (int) productionProgress;
    }

    public boolean hasProduct(){
        return product != null;
    }

    public int getProductionTotal(){
        return product.getProductionTime();
    }

    private double productionProgress;

    public void clearProgress(){
        license = null;
        product = null;
        productionProgress = 0;
    }

    public Block getBlock() {
        return (new Location(Bukkit.getServer().getWorld(blockPosKey.world()),
                blockPosKey.x(), blockPosKey.y(), blockPosKey.z())).getBlock();
    }

    public void setBlockPosKey(BlockPosKey blockPosKey){
        this.blockPosKey = blockPosKey;
    }

    public Machine(Block block, CompanyI company){
        product = null;
        productionProgress = 0;
        this.blockPosKey = BlockPosKey.from(block.getLocation());
        this.compName = company.getStockName();

    }

    public void checkHopper(){
        if (!hopperAllowed){
            return;
        }

        Block belowBlock = getBlock().getRelative(BlockFace.DOWN);

        if (!(belowBlock.getState() instanceof Hopper hopper)) {
            return;
        }

        for (int i=0; i<3;i++){
            ItemStack item = results[i];

            if (item == null){
                continue;
            }

            HashMap<Integer, ItemStack> leftovers = hopper.getInventory().addItem(item);
            results[i] = leftovers.isEmpty() ? null: leftovers.values().iterator().next();
        }
    }

    public void productionUpdate(){

        /*
        * Ensure chunk is loaded
        * */
        World world = Bukkit.getServer().getWorld(blockPosKey.world());
        if (!world.isChunkLoaded(blockPosKey.x() >> 4, blockPosKey.z() >> 4)) {return;}

        /*
        * when no product is added to the machine stop the counter
        * */
        if (!hasProduct()){
            productionProgress = 0;
            return;
        }

        /*
        * When we don't want to produce any item, stop checking progress
        * */
        if (getProductionCount() == 0){
            return;
        }

        /*
        * add the progress
        * */
        productionProgress += 1*(Market.getCompany(compName).getUpgrades().get(6).getBonus()/100.0);

        /*
        * when we don't complete the production of a given item don't continue
        * */
        if (productionProgress < product.getProductionTime()){
            return;
        }

        /*
        * Check that the item can be produced and add the item to the items
        * */
        double amount = product.getPrice();
        if (isLicensed()){
            amount = license.getPrice();
        }

        /*
        * Add item to first possible slot (3 slots in machine)
        * */
        int index = 0;
        while (index < 3){

            if(results[index] == null){
                break;
            }

            if (results[index].getType().equals(product.getMaterial()) && results[index].getAmount() < product.getMaterial().getMaxStackSize()){
                break;
            }
            index++;
        }

        if (index == 3){
            frozenByMachineFull = true;
            productionProgress = Math.min(productionProgress, product.getProductionTime());
            return;
        }
        frozenByMachineFull = false;

        if (getLicense() != null &&  getLicense().isFrozenByLicenseCost()){
            if (license.getTo().removeBal(getLicense().frozenByLicenseCost)){
                getLicense().frozenByLicenseCost = 0;
            }
            return;
        }

        AssertMet(Market.getCompany(compName).getMachines().containsValue(this), "Phantom machine not allowed: "+compName);

        if (!Market.getCompany(compName).removeBal(amount)){
            frozenByFunds = true;
            productionProgress = Math.min(productionProgress, product.getProductionTime());
            return;
        }
        frozenByFunds = false;

        if (isLicensed()){
            license.getFrom().addBal(product.getPrice()*license.getRoyaltyFee());
        }

        productionProgress -= product.getProductionTime();
        productionProgress = Math.max(productionProgress, 0);

        produceItem(index, amount);

    }

    private void produceItem(int index, double productionCost){
        if (results[index] != null){
            results[index].setAmount(results[index].getAmount() + 1);
        }else{
            results[index] = new ItemStack(product.getMaterial());
        }


        Market.getCompany(compName).update("Machine production",
                new itemLogEntry(product.getMaterial(), null, 1, productionCost), null);


        if (!productionLooped()){
            productionCount -= 1;
        }
    }

    public void setProduct(Product product){

        this.product = product;
        this.license = null;
    }
    public void setLicense(License license){
        this.product = license.getProduct();
        this.license = license;
    }

    public boolean isLicensed(){
        return license != null;
    }
}
