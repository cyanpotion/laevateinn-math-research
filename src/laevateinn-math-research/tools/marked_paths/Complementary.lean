import Weights

/- v003, manuscript lines 155–163 (V3C43–46). The entries of earlier 0 w
   are the numbers of double steps before successive unit steps. -/
namespace Complementary
open Coeff D05

/-- Flip the color of every double step, keeping all unit steps in place.
    No alternation condition is imposed on either reading. -/
def flipColors (c : Colored) : Colored := c.map (Option.map Bool.not)

theorem sameWord (c : Colored) : erase (flipColors c) = erase c := by
  induction c with
  | nil => rfl
  | cons a t ih =>
    cases a <;> simp [erase, flipColors] at ih ⊢ <;> exact ih

private theorem combined (c : Colored) (r q : Nat) :
    List.zipWith (· + ·) (marks r c) (marks q (flipColors c)) = earlier (2+r+q) (erase c) ∧
    (marks r c).sum + (marks q (flipColors c)).sum = (earlier (2+r+q) (erase c)).sum := by
  induction c generalizing r q with
  | nil => simp [marks, flipColors, erase, earlier]
  | cons a t ih =>
    cases a with
    | none =>
      obtain ⟨h, hs⟩ := ih r q
      simp [marks, flipColors, erase, earlier] at h hs ⊢
      rw [h]
      exact ⟨⟨by omega, rfl⟩, by omega⟩
    | some b =>
      cases b
      · simpa [marks, flipColors, erase, earlier, Nat.add_assoc] using ih r (q+1)
      · simpa [marks, flipColors, erase, earlier, Nat.add_assoc, Nat.add_left_comm, Nat.add_comm]
          using ih (r+1) q

/-- D03. For *any* complementary pair, the sum at the mark between u and v
    is two plus the number of double steps in u. -/
theorem complementaryColorWeights (u v : Colored) :
    let c := u ++ none :: v
    (List.zipWith (· + ·) (marks 0 c) (marks 0 (flipColors c)))[(erase u).count false]? =
      some (2 + (erase u).count true) := by
  dsimp only
  rw [(combined _ 0 0).1]
  have h : erase (u ++ none :: v) = erase u ++ false :: erase v := by simp [erase]
  rw [h]
  exact earlier_at (erase u) (erase v) 2

def pairTotal (c : Colored) : Nat := (marks 0 c).sum + (marks 0 (flipColors c)).sum

/-- D04. One pair, even a nonalternating one, has the same combined total.
    With no double steps the actual model counts just one coloring. -/
theorem complementaryTotal (c : Colored) :
    pairTotal c = 2 * (erase c).count false + inversions (erase c) ∧
    (0 < (erase c).count true → pairTotal c = weight (erase c)) := by
  have h := (combined c 0 0).2.trans (D04 (erase c) 2)
  exact ⟨h, fun hk => h.trans (weight_pos _ hk).symm⟩

/-- D04–05. Choose one representative of a complementary pair per word.
    Subtracting the base weights leaves the inversion count, whose uniform
    mean is computed by the uncolored reversal theorem in Sum. -/
theorem inversionCountAndMean (s k : Nat) (choose : Word → Colored)
    (hc : ∀ w ∈ words (s+k) k, erase (choose w) = w) :
    let ws := words (s+k) k
    ((ws.map (fun w => pairTotal (choose w) - 2*s)).sum : Rat) / ws.length =
      (s : Rat) * k / 2 := by
  dsimp only
  have he : (words (s+k) k).map (fun w => pairTotal (choose w) - 2*s) =
      (words (s+k) k).map inversions := by
    apply List.map_congr_left
    intro w hw
    rw [(complementaryTotal _).1, hc w hw, ((mem_fixed w s k).mp hw).1]
    omega
  rw [he]
  exact mean_inversions s k

/- Alternation enters only here. After j double steps, track the next
   color and the number already red for either starting color b. -/
private def nextColor (b : Bool) (j : Nat) : Bool := if j % 2 = 0 then b else !b
private def reds (b : Bool) (j : Nat) : Nat := if b then (j+1)/2 else j/2

private theorem reading (w : Word) (b : Bool) (j : Nat) :
    marks (reds b j) (paint (nextColor b j) w) =
      (earlier j w).map (fun i => 1 + reds b i) := by
  induction w generalizing j with
  | nil => rfl
  | cons a t ih =>
    cases a with
    | false => simp [marks, paint, earlier, ih]
    | true =>
      have turn : nextColor b (j+1) = !(nextColor b j) := by
        unfold nextColor
        split <;> split <;> first | rfl | omega | simp
      have inc : reds b (j+1) = if nextColor b j then reds b j + 1 else reds b j := by
        cases b <;> simp [reds, nextColor] <;> split <;> omega
      rw [earlier, ← ih (j+1), turn, inc, paint]
      cases nextColor b j <;> rfl

/-- D02. Both lists use exactly the same mark positions, including j = 0. -/
theorem startingColorLists (w : Word) :
    marks 0 (paint true w) = (earlier 0 w).map (fun j => 1 + (j+1)/2) ∧
    marks 0 (paint false w) = (earlier 0 w).map (fun j => 1 + j/2) :=
  ⟨reading w true 0, reading w false 0⟩

theorem startingColorWeights (u v : Word) :
    let w := u ++ false :: v
    let j := u.count true
    (marks 0 (paint true w))[u.count false]? = some (1 + (j+1)/2) ∧
    (marks 0 (paint false w))[u.count false]? = some (1 + j/2) ∧
    (1 + (j+1)/2) + (1 + j/2) = 2 + j ∧
    1 + (j+1)/2 = 1 + j/2 + j%2 := by
  dsimp only
  rw [(startingColorLists _).1, (startingColorLists _).2]
  simp [earlier_at]
  omega

/-- D06. The additive form also proves the sign of the difference.
    Each unit step with an odd number of preceding double steps adds one. -/
theorem startingColorDifference (w : Word) :
    (marks 0 (paint true w)).sum = (marks 0 (paint false w)).sum +
      (earlier 0 w).countP (fun j => j % 2 == 1) := by
  rw [(startingColorLists w).1, (startingColorLists w).2]
  induction earlier 0 w with
  | nil => rfl
  | cons j t ih =>
    by_cases hj : j % 2 = 1 <;> simp [hj, ih] <;> omega

/-- S has just one coloring. DS distinguishes the two starts.
    Dropping alternation preserves the sum but can change the difference
    (RRS and its complement BBS). -/
theorem boundaryExamples :
    pairTotal [none] = 2 ∧ weight [false] = 1 ∧
    (marks 0 (paint true [true,false])).sum = 2 ∧
    (marks 0 (paint false [true,false])).sum = 1 ∧
    (marks 0 [some true,some true,none]).sum = 3 ∧
    (marks 0 (flipColors [some true,some true,none])).sum = 1 ∧
    (earlier 0 [true,true,false]).countP (fun j => j % 2 == 1) = 0 := by decide

end Complementary

#print axioms Complementary.sameWord
#print axioms Complementary.complementaryColorWeights
#print axioms Complementary.complementaryTotal
#print axioms Complementary.inversionCountAndMean
#print axioms Complementary.startingColorLists
#print axioms Complementary.startingColorWeights
#print axioms Complementary.startingColorDifference
#print axioms Complementary.boundaryExamples
